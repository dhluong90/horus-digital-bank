package com.horus.bap.customer.screening;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.customer.adapter.out.persistence.screening.IdempotentOnce;
import com.horus.bap.customer.adapter.out.persistence.screening.JdbcScreeningStore;
import com.horus.bap.customer.adapter.out.persistence.screening.TransactionTx;
import com.horus.bap.customer.application.port.in.screening.ScreeningUseCase;
import com.horus.bap.customer.application.port.in.screening.ScreeningUseCase.Actor;
import com.horus.bap.customer.application.port.in.screening.ScreeningUseCase.Outcome;
import com.horus.bap.customer.application.port.in.screening.ScreeningUseCase.Proposal;
import com.horus.bap.customer.application.service.screening.ScreeningPolicy;
import com.horus.bap.customer.application.service.screening.ScreeningRefused;
import com.horus.bap.customer.application.service.screening.ScreeningService;
import com.horus.bap.customer.domain.screening.Action;
import com.horus.bap.customer.domain.screening.CaseStatus;
import com.horus.bap.customer.domain.screening.Hit;
import com.horus.bap.customer.domain.screening.HitClass;
import com.horus.bap.customer.domain.screening.RolesMode;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * ADR-0012 slice 1 on a real PostgreSQL: the hold ledger and its projection, the case, the interim hold, bound and locked
 * maker-checker, and the append-only audit. Acceptance criteria 5, 6 and 9 of the security review.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "customer.rescreen.hash-key=test-hash-key-NOT-A-SECRET", "customer.rescreen.bank-profile=false", "customer.rescreen.roles.mode=SINGLE"})
class ScreeningSliceTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=customer");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("not used");
            };
        }
    }

    @Autowired ScreeningUseCase screening;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired IdempotentExecutor idempotent;
    @Autowired PlatformTransactionManager tm;

    static final String T = "bank-a";
    static final Actor MAKER = new Actor("compliance-maker", Set.of("compliance-operator"));
    static final Actor CHECKER = new Actor("compliance-checker", Set.of("compliance-operator"));
    static final Actor CHECKER2 = new Actor("compliance-checker-2", Set.of("compliance-operator"));
    static final Actor CUSTOMER = new Actor("C-1001", Set.of("customer"));

    @BeforeEach
    void reset() {
        jdbc.sql("TRUNCATE cus_party, cus_idempotency CASCADE").update();
        jdbc.sql("""
                INSERT INTO cus_party (tenant_id, party_id, full_name, status, kyc_state, segment, restricted, channel)
                VALUES ('bank-a', 'C-1001', 'Satish Kumar', 'ACTIVE', 'CURRENT', 'PRESTIGE', false, 'PWA'),
                       ('bank-b', 'C-1001', 'Other Tenant Party', 'ACTIVE', 'CURRENT', 'RETAIL', false, 'API')
                """).update();
    }

    static String key() {
        return UUID.randomUUID().toString();
    }

    static Hit hit(String entry, String version, int score, HitClass cls, String run) {
        return new Hit("C-1001", "OFAC_SDN", entry, version, score, cls, run, Map.of("OFAC_SDN", "2026.12.15"));
    }

    boolean restricted() {
        return jdbc.sql("SELECT restricted FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").query(Boolean.class).single();
    }

    String status() {
        return jdbc.sql("SELECT status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").query(String.class).single();
    }

    long audit(String subjectId, String event) {
        return jdbc.sql("SELECT count(*) FROM customer_audit.cus_control_audit WHERE tenant_id = 'bank-a' AND subject_id = ? AND event = ?")
                .params(subjectId, event).query(Long.class).single();
    }

    long activeHolds() {
        return jdbc.sql("SELECT count(*) FROM cus_party_hold WHERE tenant_id = 'bank-a' AND party_id = 'C-1001' AND status = 'ACTIVE'")
                .query(Long.class).single();
    }

    void foreignHold(String kind, String sourceType, String sourceId) {
        jdbc.sql("INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at) "
                + "VALUES ('bank-a', ?, 'C-1001', ?, ?, ?, 'ACTIVE', 'SYSTEM', 'fraud-engine', now())").params("hld-" + key(), kind, sourceType, sourceId).update();
        // the database derives the flags from the hold
    }

    ScreeningRefused refusal(Runnable r) {
        return (ScreeningRefused) catchThrowable(r);
    }

    static Throwable catchThrowable(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            return t;
        }
        throw new AssertionError("expected a refusal");
    }

    // ---- the case and the interim hold ----

    @Test
    void aTrueHitOpensACaseAndPlacesTheInterimHoldByTheSystem() {
        var opened = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThat(opened.outcome()).isEqualTo(Outcome.OPENED);
        assertThat(opened.interimHoldPlaced()).isTrue();
        assertThat(restricted()).isTrue();
        assertThat(status()).isEqualTo("ACTIVE");
        assertThat(jdbc.sql("SELECT actor_type FROM cus_party_hold WHERE tenant_id = 'bank-a' AND kind = 'INTERIM'").query(String.class).single())
                .isEqualTo("SYSTEM");
        assertThat(audit(opened.caseId(), "CASE_OPENED")).isEqualTo(1);
        assertThat(audit(opened.caseId(), "INTERIM_HOLD_PLACED")).isEqualTo(1);
        var c = screening.getCase(T, opened.caseId());
        assertThat(c.runId()).isEqualTo("run-1");
        assertThat(c.listVersions()).containsEntry("OFAC_SDN", "2026.12.15");
    }

    @Test
    void aPossibleHitOpensACaseButPlacesNoHold() {
        var opened = screening.openCase(T, hit("E-78", "v1", 72, HitClass.POSSIBLE_HIT, "run-1"));
        assertThat(opened.interimHoldPlaced()).isFalse();
        assertThat(restricted()).isFalse();
        assertThat(activeHolds()).isZero();
    }

    @Test
    void theSameMatchInALaterRunOnlyAdvancesTheSeenRunAndTheVersion() {
        var first = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        long v1 = screening.getCase(T, first.caseId()).version();
        var again = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-2"));
        assertThat(again.caseId()).isEqualTo(first.caseId());
        assertThat(again.outcome()).isEqualTo(Outcome.SEEN);
        var c = screening.getCase(T, first.caseId());
        assertThat(c.lastSeenRunId()).isEqualTo("run-2");
        assertThat(c.version()).isGreaterThan(v1);
        assertThat(activeHolds()).isEqualTo(1);
        // a replayed page of run-2 changes nothing
        screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-2"));
        assertThat(screening.getCase(T, first.caseId()).version()).isEqualTo(c.version());
    }

    @Test
    void aPossibleHitThatBecomesATrueHitPlacesTheInterimHold() {
        var first = screening.openCase(T, hit("E-78", "v1", 72, HitClass.POSSIBLE_HIT, "run-1"));
        var later = screening.openCase(T, hit("E-78", "v1", 97, HitClass.TRUE_HIT, "run-2"));
        assertThat(later.caseId()).isEqualTo(first.caseId());
        assertThat(later.interimHoldPlaced()).isTrue();
        assertThat(restricted()).isTrue();
    }

    @Test
    void aDismissedCaseReopensWhenTheClassRisesButNotOnTheSameAnswer() {
        var first = screening.openCase(T, hit("E-78", "v1", 72, HitClass.POSSIBLE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, first.caseId(), Action.DISMISS, "Different date of birth", key());
        screening.approve(T, CHECKER, p.changeId(), key());
        assertThat(screening.getCase(T, first.caseId()).status()).isEqualTo(CaseStatus.DISMISSED);
        assertThat(screening.openCase(T, hit("E-78", "v1", 72, HitClass.POSSIBLE_HIT, "run-2")).outcome()).isEqualTo(Outcome.SEEN);
        assertThat(screening.getCase(T, first.caseId()).status()).isEqualTo(CaseStatus.DISMISSED);
        var reopened = screening.openCase(T, hit("E-78", "v1", 97, HitClass.TRUE_HIT, "run-3"));
        assertThat(reopened.outcome()).isEqualTo(Outcome.REOPENED);
        assertThat(reopened.interimHoldPlaced()).isTrue();
        assertThat(screening.getCase(T, first.caseId()).status()).isEqualTo(CaseStatus.OPEN);
        assertThat(audit(first.caseId(), "CASE_REOPENED")).isEqualTo(1);
    }

    @Test
    void aDismissedCaseReopensWhenTheEntryVersionChanged() {
        var first = screening.openCase(T, hit("E-78", "v1", 72, HitClass.POSSIBLE_HIT, "run-1"));
        screening.approve(T, CHECKER, screening.propose(T, MAKER, first.caseId(), Action.DISMISS, "Different person", key()).changeId(), key());
        var again = screening.openCase(T, hit("E-78", "v2", 72, HitClass.POSSIBLE_HIT, "run-2"));
        assertThat(again.outcome()).isEqualTo(Outcome.REOPENED);
        assertThat(screening.getCase(T, first.caseId()).entryVersion()).isEqualTo("v2");
    }

    // ---- maker-checker ----

    @Test
    void restrictConvertsTheInterimHoldAndOnlyADifferentPersonApproves() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Name, date of birth and country match", key());
        assertThat(p.status().name()).isEqualTo("PENDING");
        assertThat(screening.getCase(T, o.caseId()).status()).isEqualTo(CaseStatus.PROPOSED);

        assertThat(refusal(() -> screening.approve(T, MAKER, p.changeId(), key())).code()).isEqualTo("MAKER_CANNOT_APPROVE");
        assertThat(restricted()).isTrue(); // still the interim hold
        assertThat(screening.getCase(T, o.caseId()).status()).isEqualTo(CaseStatus.PROPOSED);

        Proposal done = screening.approve(T, CHECKER, p.changeId(), key());
        assertThat(done.status().name()).isEqualTo("APPROVED");
        assertThat(done.checkerId()).isEqualTo("compliance-checker");
        assertThat(screening.getCase(T, o.caseId()).status()).isEqualTo(CaseStatus.RESTRICTED);
        assertThat(jdbc.sql("SELECT kind FROM cus_party_hold WHERE tenant_id = 'bank-a' AND status = 'ACTIVE'").query(String.class).list())
                .containsExactly("RESTRICT");
        assertThat(restricted()).isTrue();
        assertThat(audit(o.caseId(), "HOLD_CONVERTED")).isEqualTo(1);
        assertThat(audit(p.changeId(), "PROPOSED")).isEqualTo(1);
        assertThat(audit(p.changeId(), "APPROVED")).isEqualTo(1);
    }

    @Test
    void suspendPlacesASuspendHold() {
        var o = screening.openCase(T, hit("E-90", "v1", 95, HitClass.TRUE_HIT, "run-1"));
        screening.approve(T, CHECKER, screening.propose(T, MAKER, o.caseId(), Action.SUSPEND, "Conduct review", key()).changeId(), key());
        assertThat(status()).isEqualTo("SUSPENDED");
        assertThat(restricted()).isFalse(); // the interim hold was converted to a suspend hold
    }

    @Test
    void aCustomerOrOtherRoleCannotPropose() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThat(refusal(() -> screening.propose(T, CUSTOMER, o.caseId(), Action.RESTRICT, "x", key())).code()).isEqualTo("MAKER_ROLE_REQUIRED");
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
        assertThat(refusal(() -> screening.approve(T, CUSTOMER, p.changeId(), key())).code()).isEqualTo("CHECKER_ROLE_REQUIRED");
    }

    @Test
    void aSecondProposalIsRefusedWhilePendingAndRejectingReopensTheQuestion() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.DISMISS, "Looks like a namesake", key());
        assertThat(refusal(() -> screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key())).status()).isEqualTo(409);
        assertThat(refusal(() -> screening.reject(T, MAKER, p.changeId(), "withdrawn", key())).code()).isEqualTo("MAKER_CANNOT_APPROVE");
        Proposal rejected = screening.reject(T, CHECKER, p.changeId(), "It is the listed person", key());
        assertThat(rejected.status().name()).isEqualTo("REJECTED");
        assertThat(screening.getCase(T, o.caseId()).status()).isEqualTo(CaseStatus.OPEN);
        assertThat(restricted()).isTrue(); // the interim hold stays until an approved proposal drops it
        assertThat(refusal(() -> screening.approve(T, CHECKER2, p.changeId(), key())).code()).isEqualTo("PROPOSAL_NOT_PENDING");
        screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
    }

    @Test
    void anApprovalIsRefusedWhenARunChangedTheCaseAfterTheProposal() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.DISMISS, "Namesake", key());
        screening.openCase(T, hit("E-77", "v1", 99, HitClass.TRUE_HIT, "run-2")); // a later run sees it again
        assertThat(refusal(() -> screening.approve(T, CHECKER, p.changeId(), key())).code()).isEqualTo("CASE_CHANGED");
        assertThat(restricted()).isTrue();
        screening.reject(T, CHECKER, p.changeId(), "The case changed", key());
        Proposal again = screening.propose(T, MAKER, o.caseId(), Action.DISMISS, "Namesake, checked again", key());
        assertThat(screening.approve(T, CHECKER, again.changeId(), key()).status().name()).isEqualTo("APPROVED");
        assertThat(restricted()).isFalse();
    }

    @Test
    void twoCheckersApprovingAtOnceApplyExactlyOnce() throws Exception {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Object> a = pool.submit(() -> attempt(go, CHECKER, p.changeId()));
            Future<Object> b = pool.submit(() -> attempt(go, CHECKER2, p.changeId()));
            go.countDown();
            Object ra = a.get();
            Object rb = b.get();
            long applied = java.util.stream.Stream.of(ra, rb).filter(r -> r instanceof Proposal).count();
            assertThat(applied).isEqualTo(1);
            Object loser = ra instanceof Proposal ? rb : ra;
            assertThat(((ScreeningRefused) loser).code()).isEqualTo("PROPOSAL_NOT_PENDING");
        } finally {
            pool.shutdownNow();
        }
        assertThat(audit(p.changeId(), "APPROVED")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM cus_party_hold WHERE tenant_id = 'bank-a' AND kind = 'RESTRICT'").query(Long.class).single()).isEqualTo(1);
    }

    private Object attempt(CountDownLatch go, Actor who, String changeId) throws InterruptedException {
        go.await();
        try {
            return screening.approve(T, who, changeId, key());
        } catch (ScreeningRefused e) {
            return e;
        }
    }

    @Test
    void aReplayedApprovalReturnsTheStoredResultAndWritesNothingMore() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
        String k = key();
        Proposal first = screening.approve(T, CHECKER, p.changeId(), k);
        Proposal replay = screening.approve(T, CHECKER, p.changeId(), k);
        assertThat(replay).isEqualTo(first);
        assertThat(audit(p.changeId(), "APPROVED")).isEqualTo(1);
        assertThat(refusal(() -> screening.approve(T, CHECKER, p.changeId(), null)).code()).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
    }

    @Test
    void aProposalOrCaseOfAnotherTenantIsNotFound() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
        assertThat(refusal(() -> screening.getCase("bank-b", o.caseId())).status()).isEqualTo(404);
        assertThat(refusal(() -> screening.propose("bank-b", MAKER, o.caseId(), Action.RESTRICT, "Match", key())).status()).isEqualTo(404);
        assertThat(refusal(() -> screening.approve("bank-b", CHECKER, p.changeId(), key())).status()).isEqualTo(404);
        assertThat(restricted()).isTrue();
    }

    // ---- the hold ledger ----

    @Test
    void liftingOneOfTwoCaseHoldsLeavesThePartyRestricted() {
        var sanctions = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        var conduct = screening.openCase(T, hit("E-91", "v1", 91, HitClass.TRUE_HIT, "run-1"));
        screening.approve(T, CHECKER, screening.propose(T, MAKER, sanctions.caseId(), Action.RESTRICT, "Sanctions match", key()).changeId(), key());
        screening.approve(T, CHECKER, screening.propose(T, MAKER, conduct.caseId(), Action.RESTRICT, "Conduct match", key()).changeId(), key());
        assertThat(activeHolds()).isEqualTo(2);

        Proposal lift = screening.propose(T, MAKER, conduct.caseId(), Action.LIFT, "Conduct review closed", key());
        Proposal done = screening.approve(T, CHECKER, lift.changeId(), key());
        assertThat(done.stillHeldBy()).isEqualTo(1);
        assertThat(restricted()).isTrue();
        assertThat(screening.getCase(T, conduct.caseId()).status()).isEqualTo(CaseStatus.CLOSED);
        assertThat(screening.getCase(T, sanctions.caseId()).status()).isEqualTo(CaseStatus.RESTRICTED);
    }

    @Test
    void aSanctionsLiftLeavesAFraudSuspendInPlace() {
        var sanctions = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        screening.approve(T, CHECKER, screening.propose(T, MAKER, sanctions.caseId(), Action.RESTRICT, "Sanctions match", key()).changeId(), key());
        foreignHold("SUSPEND", "FRAUD", "fraud-case-12");
        Proposal done = screening.approve(T, CHECKER,
                screening.propose(T, MAKER, sanctions.caseId(), Action.LIFT, "Delisted", key()).changeId(), key());
        assertThat(done.stillHeldBy()).isEqualTo(1);
        assertThat(status()).isEqualTo("SUSPENDED");
        assertThat(restricted()).isFalse();
    }

    @Test
    void releasingTheLastHoldRestoresTheLifecycleStatus() {
        var o = screening.openCase(T, hit("E-90", "v1", 95, HitClass.TRUE_HIT, "run-1"));
        screening.approve(T, CHECKER, screening.propose(T, MAKER, o.caseId(), Action.SUSPEND, "Conduct", key()).changeId(), key());
        assertThat(status()).isEqualTo("SUSPENDED");
        Proposal done = screening.approve(T, CHECKER, screening.propose(T, MAKER, o.caseId(), Action.LIFT, "Cleared", key()).changeId(), key());
        assertThat(done.stillHeldBy()).isZero();
        assertThat(status()).isEqualTo("ACTIVE");
        assertThat(restricted()).isFalse();
    }

    @Test
    void liftNeedsACaseThatOwnsAFinalHold() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThat(refusal(() -> screening.propose(T, MAKER, o.caseId(), Action.LIFT, "Too early", key())).code()).isEqualTo("CASE_NOT_OPEN");
    }

    @Test
    void legacyHoldsSurviveTheMigrationAndAreAudited() {
        // its own database: the audit schema is one per database
        jdbc.sql("CREATE DATABASE legacy_check").update();
        String url = POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/legacy_check");
        Flyway old = Flyway.configure().dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()).schemas("customer")
                .defaultSchema("customer").createSchemas(true).locations("classpath:db/migration").target("7").load();
        old.migrate();
        JdbcClient legacy = JdbcClient.create(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                url + "&currentSchema=customer", POSTGRES.getUsername(), POSTGRES.getPassword()));
        legacy.sql("INSERT INTO cus_party (tenant_id, party_id, full_name, status, restricted) VALUES "
                + "('bank-a', 'L-1', 'Old Restricted', 'SUSPENDED', true), ('bank-a', 'L-2', 'Old Clean', 'ACTIVE', false)").update();
        Flyway.configure().dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()).schemas("customer")
                .defaultSchema("customer").locations("classpath:db/migration").placeholders(Map.of("runtime_role", "")).load().migrate();
        assertThat(legacy.sql("SELECT kind FROM cus_party_hold WHERE party_id = 'L-1' AND source_type = 'LEGACY' AND status = 'ACTIVE' ORDER BY kind")
                .query(String.class).list()).containsExactly("RESTRICT", "SUSPEND");
        assertThat(legacy.sql("SELECT count(*) FROM cus_party_hold WHERE party_id = 'L-2'").query(Long.class).single()).isZero();
        assertThat(legacy.sql("SELECT lifecycle_status FROM cus_party WHERE party_id = 'L-1'").query(String.class).single()).isEqualTo("ACTIVE");
        assertThat(legacy.sql("SELECT party_id FROM customer_audit.cus_control_audit WHERE event = 'LEGACY_HOLD_PLACED' ORDER BY subject_id")
                .query(String.class).list()).containsExactly("L-1", "L-1");
        // the projection of the migrated party is unchanged
        assertThat(legacy.sql("SELECT restricted || ',' || status FROM cus_party WHERE party_id = 'L-1'").query(String.class).single())
                .isEqualTo("true,SUSPENDED");
    }

    // ---- roles mode and enabled actions ----

    ScreeningService serviceWith(ScreeningPolicy policy) {
        return new ScreeningService(new JdbcScreeningStore(jdbc, json), new IdempotentOnce(idempotent), new TransactionTx(new TransactionTemplate(tm)),
                Clock.systemUTC(), policy, () -> "cas-" + key(), () -> "chg-" + key(), () -> "hld-" + key(), () -> "cau-" + key(),
                new com.horus.bap.customer.adapter.out.persistence.screening.HmacSeal("test-hash-key-NOT-A-SECRET"));
    }

    @Test
    void inSplitModeAnAnalystProposesAndAnApproverDecidesDismissAndLift() {
        var split = serviceWith(new ScreeningPolicy(true, RolesMode.SPLIT, "compliance-operator", "compliance-analyst", "compliance-approver",
                Set.of(Action.RESTRICT, Action.SUSPEND), HitClass.TRUE_HIT));
        Actor analyst = new Actor("ana", Set.of("compliance-analyst"));
        Actor approver = new Actor("app", Set.of("compliance-approver"));
        var o = split.openCase(T, hit("E-78", "v1", 72, HitClass.POSSIBLE_HIT, "run-1"));
        assertThat(refusal(() -> split.propose(T, MAKER, o.caseId(), Action.DISMISS, "Namesake", key())).code()).isEqualTo("MAKER_ROLE_REQUIRED");
        Proposal p = split.propose(T, analyst, o.caseId(), Action.DISMISS, "Namesake", key());
        assertThat(refusal(() -> split.approve(T, CHECKER, p.changeId(), key())).code()).isEqualTo("CHECKER_ROLE_REQUIRED");
        assertThat(refusal(() -> split.approve(T, analyst, p.changeId(), key())).code()).isEqualTo("MAKER_CANNOT_APPROVE");
        assertThat(split.approve(T, approver, p.changeId(), key()).status().name()).isEqualTo("APPROVED");
    }

    @Test
    void anActionTheBankDidNotEnableIsRefusedWith422() {
        var restrictOnly = serviceWith(new ScreeningPolicy(false, RolesMode.SINGLE, "compliance-operator", "a", "b", Set.of(Action.RESTRICT),
                HitClass.TRUE_HIT));
        var o = restrictOnly.openCase(T, hit("E-90", "v1", 95, HitClass.TRUE_HIT, "run-1"));
        ScreeningRefused e = refusal(() -> restrictOnly.propose(T, MAKER, o.caseId(), Action.SUSPEND, "Conduct", key()));
        assertThat(e.status()).isEqualTo(422);
        assertThat(e.code()).isEqualTo("ACTION_NOT_ENABLED");
    }

    @Test
    void withTheInterimHoldOffATrueHitPlacesNone() {
        var off = serviceWith(new ScreeningPolicy(false, RolesMode.SINGLE, "compliance-operator", "a", "b", Set.of(Action.RESTRICT), null));
        assertThat(off.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1")).interimHoldPlaced()).isFalse();
        assertThat(restricted()).isFalse();
    }

    // ---- the audit is append-only ----

    @Test
    void theAuditTableRefusesUpdateDeleteAndTruncateEvenFromASuperuser() {
        screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThatThrownBy(() -> jdbc.sql("UPDATE customer_audit.cus_control_audit SET actor = 'someone'").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM customer_audit.cus_control_audit").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE customer_audit.cus_control_audit").update()).rootCause().hasMessageContaining("append-only");
        assertThat(jdbc.sql("SELECT count(*) FROM customer_audit.cus_control_audit").query(Long.class).single()).isPositive();
        assertThat(jdbc.sql("SELECT string_agg(tgenabled::text, '') FROM pg_trigger WHERE tgrelid = 'customer_audit.cus_control_audit'::regclass AND NOT tgisinternal")
                .query(String.class).single()).as("ENABLE ALWAYS").isEqualTo("AA");
    }

    @Test
    void theAuditTableAndSchemaBelongToTheDedicatedRoleAndNobodyIsAMemberInTheSingleUserSetup() {
        assertThat(jdbc.sql("SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid = 'customer_audit.cus_control_audit'::regclass").query(String.class).single())
                .isEqualTo("customer_audit_owner");
        assertThat(jdbc.sql("SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname = 'customer_audit'").query(String.class).single())
                .isEqualTo("customer_audit_owner");
        var grants = jdbc.sql("""
                SELECT pg_get_userbyid(grantee), string_agg(privilege_type, ',' ORDER BY privilege_type)
                FROM aclexplode((SELECT relacl FROM pg_class WHERE oid = 'customer_audit.cus_control_audit'::regclass)) GROUP BY 1
                """).query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list();
        assertThat(grants).contains(Map.entry(POSTGRES.getUsername(), "INSERT,SELECT"), Map.entry("customer_audit_reader", "SELECT"));
        assertThat(grants).filteredOn(g -> !g.getKey().equals("customer_audit_owner")).noneMatch(g -> g.getValue().contains("UPDATE") || g.getValue().contains("DELETE") || g.getValue().contains("TRUNCATE"));
    }

    @Test
    void auditRowsNameThePartyTheCaseTheSealTheReasonsAndTheCorrelation() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        String k1 = key();
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.DISMISS, "Looks like a namesake", k1);
        String k2 = key();
        screening.reject(T, CHECKER, p.changeId(), "It is the listed person", k2);
        var proposed = jdbc.sql("SELECT party_id, case_id, content_hash, reason, correlation_id FROM customer_audit.cus_control_audit WHERE subject_id = ? AND event = 'PROPOSED'")
                .params(p.changeId()).query((rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5))).single();
        assertThat(proposed.get(0)).isEqualTo("C-1001");
        assertThat(proposed.get(1)).isEqualTo(o.caseId());
        assertThat(proposed.get(2)).hasSize(64);
        assertThat(proposed.get(3)).isEqualTo("Looks like a namesake");
        assertThat(proposed.get(4)).isEqualTo(k1);
        var rejected = jdbc.sql("SELECT decision_reason, correlation_id, party_id FROM customer_audit.cus_control_audit WHERE subject_id = ? AND event = 'REJECTED'")
                .params(p.changeId()).query((rs, n) -> List.of(rs.getString(1), rs.getString(2), rs.getString(3))).single();
        assertThat(rejected).containsExactly("It is the listed person", k2, "C-1001");
        assertThat(jdbc.sql("SELECT reason_code FROM customer_audit.cus_control_audit WHERE event = 'INTERIM_HOLD_PLACED' AND subject_id = ?").params(o.caseId()).query(String.class).single())
                .isEqualTo("TRUE_HIT");
    }

    @Test
    void aRefusedSelfApprovalIsAuditedEvenThoughItsTransactionRollsBack() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
        assertThat(refusal(() -> screening.approve(T, MAKER, p.changeId(), key())).code()).isEqualTo("MAKER_CANNOT_APPROVE");
        assertThat(refusal(() -> screening.approve(T, CUSTOMER, p.changeId(), key())).code()).isEqualTo("CHECKER_ROLE_REQUIRED");
        var rows = jdbc.sql("SELECT actor, reason_code, party_id FROM customer_audit.cus_control_audit WHERE subject_id = ? AND event = 'REFUSED' ORDER BY actor")
                .params(p.changeId()).query((rs, n) -> rs.getString(1) + "/" + rs.getString(2) + "/" + rs.getString(3)).list();
        assertThat(rows).containsExactly("C-1001/CHECKER_ROLE_REQUIRED/C-1001", "compliance-maker/MAKER_CANNOT_APPROVE/C-1001");
        assertThat(screening.getCase(T, o.caseId()).status()).isEqualTo(CaseStatus.PROPOSED);
    }

    @Test
    void aForgedProposalIsRefusedBecauseTheSealIsKeyed() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        Proposal p = screening.propose(T, MAKER, o.caseId(), Action.RESTRICT, "Match", key());
        // a writer who can edit the row (here: a superuser, past the guard trigger) changes the maker and cannot recompute the seal
        jdbc.sql("ALTER TABLE cus_control_change DISABLE TRIGGER cus_control_change_append_only").update();
        try {
            jdbc.sql("UPDATE cus_control_change SET maker_id = 'compliance-checker' WHERE change_id = ?").params(p.changeId()).update();
        } finally {
            jdbc.sql("ALTER TABLE cus_control_change ENABLE ALWAYS TRIGGER cus_control_change_append_only").update();
        }
        assertThat(refusal(() -> screening.approve(T, CHECKER2, p.changeId(), key())).code()).isEqualTo("PROPOSAL_TAMPERED");
        assertThat(jdbc.sql("SELECT count(*) FROM customer_audit.cus_control_audit WHERE subject_id = ? AND event = 'REFUSED' AND reason_code = 'PROPOSAL_TAMPERED'")
                .params(p.changeId()).query(Long.class).single()).isEqualTo(1);
    }

    // ---- the projection cannot drift ----

    @Test
    void aDirectWriteOfTheFlagsThatDisagreesWithTheHoldsIsRefused() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThat(restricted()).isTrue();
        assertThatThrownBy(() -> jdbc.sql("UPDATE cus_party SET restricted = false WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").update())
                .rootCause().hasMessageContaining("follow the active holds");
        assertThatThrownBy(() -> jdbc.sql("UPDATE cus_party SET status = 'SUSPENDED' WHERE tenant_id = 'bank-b' AND party_id = 'C-1001'").update())
                .rootCause().hasMessageContaining("follow the active holds");
        // closing a restricted party is a lifecycle change: the restriction stays, and the status is carried into lifecycle_status
        jdbc.sql("UPDATE cus_party SET status = 'CLOSED' WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").update();
        assertThat(restricted()).isTrue();
        assertThat(jdbc.sql("SELECT lifecycle_status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").query(String.class).single())
                .isEqualTo("CLOSED");
        assertThat(o.caseId()).isNotNull();
    }

    @Test
    void aNewPartyCannotStartRestricted() {
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO cus_party (tenant_id, party_id, full_name, restricted) VALUES ('bank-a', 'N-1', 'New', true)").update())
                .rootCause().hasMessageContaining("place a hold");
    }

    @Test
    void aHoldWithoutAPartyAndADeleteOfAHoldAreRefused() {
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at) "
                + "VALUES ('bank-a', 'h-x', 'NOBODY', 'RESTRICT', 'FRAUD', 'f1', 'ACTIVE', 'SYSTEM', 'x', now())").update()).rootCause().hasMessageContaining("cus_party_hold");
        screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM cus_party_hold").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM cus_party WHERE party_id = 'C-1001' AND tenant_id = 'bank-a'").update()).rootCause().hasMessageContaining("foreign key");
        assertThatThrownBy(() -> jdbc.sql("UPDATE cus_party_hold SET kind = 'SUSPEND'").update()).rootCause().hasMessageContaining("append-only");
    }

    @Test
    void aProposalOfACaseOfAnotherPartyIsRefusedByTheKey() {
        var o = screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        jdbc.sql("INSERT INTO cus_party (tenant_id, party_id, full_name) VALUES ('bank-a', 'C-2002', 'Other')").update();
        assertThatThrownBy(() -> jdbc.sql("INSERT INTO cus_control_change (tenant_id, change_id, case_id, case_version, party_id, action, reason, content_hash, status, maker_id, proposed_at) "
                + "VALUES ('bank-a', 'chg-x', ?, 1, 'C-2002', 'RESTRICT', 'r', 'h', 'PENDING', 'm', now())").params(o.caseId()).update())
                .rootCause().hasMessageContaining("foreign key");
    }

    /** Random runs, proposals, decisions and direct writes: after every step the flags equal the projection of the active holds. */
    @Test
    void theFlagsNeverDriftFromTheHoldsUnderRandomSequences() {
        java.util.Random rnd = new java.util.Random(309);
        List<String> cases = new java.util.ArrayList<>();
        List<String> pending = new java.util.ArrayList<>();
        Action[] actions = Action.values();
        for (int step = 0; step < 300; step++) {
            try {
                switch (rnd.nextInt(6)) {
                    case 0 -> cases.add(screening.openCase(T, hit("E-" + rnd.nextInt(4), "v" + rnd.nextInt(2), 70 + rnd.nextInt(30),
                            rnd.nextBoolean() ? HitClass.TRUE_HIT : HitClass.POSSIBLE_HIT, "run-" + step)).caseId());
                    case 1 -> {
                        if (!cases.isEmpty()) {
                            pending.add(screening.propose(T, MAKER, cases.get(rnd.nextInt(cases.size())), actions[rnd.nextInt(actions.length)], "reason " + step, key()).changeId());
                        }
                    }
                    case 2 -> {
                        if (!pending.isEmpty()) {
                            screening.approve(T, CHECKER, pending.remove(rnd.nextInt(pending.size())), key());
                        }
                    }
                    case 3 -> {
                        if (!pending.isEmpty()) {
                            screening.reject(T, CHECKER, pending.remove(rnd.nextInt(pending.size())), "no " + step, key());
                        }
                    }
                    case 4 -> foreignHold(rnd.nextBoolean() ? "SUSPEND" : "RESTRICT", "FRAUD", "f-" + rnd.nextInt(3));
                    default -> jdbc.sql("UPDATE cus_party SET restricted = ?, status = ? WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'")
                            .params(rnd.nextBoolean(), rnd.nextBoolean() ? "SUSPENDED" : "ACTIVE").update();
                }
            } catch (ScreeningRefused | org.springframework.dao.DataAccessException expected) {
                // refused: the transaction rolled back
            }
            var holds = jdbc.sql("SELECT hold_id, party_id, kind, source_type, source_id FROM cus_party_hold WHERE tenant_id = 'bank-a' AND party_id = 'C-1001' AND status = 'ACTIVE'")
                    .query((rs, n) -> new com.horus.bap.customer.domain.screening.Hold(rs.getString(1), rs.getString(2),
                            com.horus.bap.customer.domain.screening.HoldKind.valueOf(rs.getString(3)), rs.getString(4), rs.getString(5))).list();
            var expected = com.horus.bap.customer.domain.screening.Projection.of(
                    jdbc.sql("SELECT lifecycle_status FROM cus_party WHERE tenant_id = 'bank-a' AND party_id = 'C-1001'").query(String.class).single(), holds);
            assertThat(new com.horus.bap.customer.domain.screening.Projection(restricted(), status())).as("step %d", step).isEqualTo(expected);
        }
    }

}
