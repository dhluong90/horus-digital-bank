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
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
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
        jdbc.sql("TRUNCATE cus_party_hold, cus_control_change, cus_screening_case, cus_party, cus_idempotency").update();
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
        return jdbc.sql("SELECT count(*) FROM cus_control_audit WHERE tenant_id = 'bank-a' AND subject_id = ? AND event = ?")
                .params(subjectId, event).query(Long.class).single();
    }

    long activeHolds() {
        return jdbc.sql("SELECT count(*) FROM cus_party_hold WHERE tenant_id = 'bank-a' AND party_id = 'C-1001' AND status = 'ACTIVE'")
                .query(Long.class).single();
    }

    void foreignHold(String kind, String sourceType, String sourceId) {
        jdbc.sql("INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at) "
                + "VALUES ('bank-a', ?, 'C-1001', ?, ?, ?, 'ACTIVE', 'SYSTEM', 'fraud-engine', now())").params("hld-" + key(), kind, sourceType, sourceId).update();
        // another control writes its own hold and the same projection
        jdbc.sql("UPDATE cus_party SET status = 'SUSPENDED' WHERE tenant_id = 'bank-a' AND party_id = 'C-1001' AND ? = 'SUSPEND'").params(kind).update();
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
    void legacyHoldsSurviveTheMigration() {
        String url = POSTGRES.getJdbcUrl();
        Flyway old = Flyway.configure().dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()).schemas("legacy_check")
                .defaultSchema("legacy_check").createSchemas(true).locations("classpath:db/migration").target("7").load();
        old.migrate();
        JdbcClient legacy = JdbcClient.create(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                url + "&currentSchema=legacy_check", POSTGRES.getUsername(), POSTGRES.getPassword()));
        legacy.sql("INSERT INTO cus_party (tenant_id, party_id, full_name, status, restricted) VALUES "
                + "('bank-a', 'L-1', 'Old Restricted', 'SUSPENDED', true), ('bank-a', 'L-2', 'Old Clean', 'ACTIVE', false)").update();
        Flyway.configure().dataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword()).schemas("legacy_check")
                .defaultSchema("legacy_check").locations("classpath:db/migration").load().migrate();
        assertThat(legacy.sql("SELECT kind FROM cus_party_hold WHERE party_id = 'L-1' AND source_type = 'LEGACY' AND status = 'ACTIVE' ORDER BY kind")
                .query(String.class).list()).containsExactly("RESTRICT", "SUSPEND");
        assertThat(legacy.sql("SELECT count(*) FROM cus_party_hold WHERE party_id = 'L-2'").query(Long.class).single()).isZero();
        assertThat(legacy.sql("SELECT lifecycle_status FROM cus_party WHERE party_id = 'L-1'").query(String.class).single()).isEqualTo("ACTIVE");
    }

    // ---- roles mode and enabled actions ----

    ScreeningService serviceWith(ScreeningPolicy policy) {
        return new ScreeningService(new JdbcScreeningStore(jdbc, json), new IdempotentOnce(idempotent), new TransactionTx(new TransactionTemplate(tm)),
                Clock.systemUTC(), policy, () -> "cas-" + key(), () -> "chg-" + key(), () -> "hld-" + key(), () -> "cau-" + key());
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
    void theAuditTableRefusesUpdateDeleteAndTruncateEvenFromTheMigrationUser() {
        screening.openCase(T, hit("E-77", "v1", 96, HitClass.TRUE_HIT, "run-1"));
        assertThatThrownBy(() -> jdbc.sql("UPDATE cus_control_audit SET actor = 'someone'").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM cus_control_audit").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE cus_control_audit").update()).rootCause().hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE cus_control_audit CASCADE").update()).rootCause().hasMessageContaining("append-only");
        assertThat(jdbc.sql("SELECT count(*) FROM cus_control_audit").query(Long.class).single()).isPositive();
    }

    @Test
    void theAuditTableBelongsToADedicatedRoleAndTheServiceRoleHoldsOnlySelectAndInsert() {
        assertThat(jdbc.sql("SELECT pg_get_userbyid(relowner) FROM pg_class WHERE oid = 'cus_control_audit'::regclass").query(String.class).single())
                .isEqualTo("customer_audit_owner");
        var grants = jdbc.sql("""
                SELECT pg_get_userbyid(grantee), string_agg(privilege_type, ',' ORDER BY privilege_type)
                FROM aclexplode((SELECT relacl FROM pg_class WHERE oid = 'cus_control_audit'::regclass)) GROUP BY 1
                """).query((rs, n) -> Map.entry(rs.getString(1), rs.getString(2))).list();
        assertThat(grants).contains(Map.entry(POSTGRES.getUsername(), "INSERT,SELECT"), Map.entry("customer_audit_reader", "SELECT"));
        assertThat(grants).filteredOn(g -> !g.getKey().equals("customer_audit_owner")).noneMatch(g -> g.getValue().contains("UPDATE") || g.getValue().contains("DELETE") || g.getValue().contains("TRUNCATE"));
        assertThat(jdbc.sql("SELECT count(*) FROM pg_auth_members WHERE roleid = 'customer_audit_owner'::regrole").query(Long.class).single())
                .as("nobody stays a member of the owner role").isZero();
    }
}
