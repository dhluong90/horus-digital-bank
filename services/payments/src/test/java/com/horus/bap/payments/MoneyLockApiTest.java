package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.MoneyLockUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import com.horus.bap.payments.domain.model.AccountBalance;
import com.horus.bap.payments.domain.model.AccountFacts;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Money Lock (#306, D-102) against a real PostgreSQL and the OpenAPI contract, with core-acl liens, the core reads and iam replaced
 * at their ports. Satish (C-1001) locks SGD 5,000.00 of the SGD 6,000.00 in savings 100-200001-1.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false", "payments.money-lock.enabled=true",
        "payments.money-lock.release-interval=PT1H"})
@AutoConfigureMockMvc
class MoneyLockApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payments");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /**
     * The release job runs once at start-up (fixedDelay has no initial delay), and in a full module run that run can land inside the
     * first test and claim its rows, so these tests drive releaseDue and reconcilePlacing themselves and the scheduler never fires.
     */
    @TestConfiguration
    static class NoScheduledRuns {
        @Bean
        ThreadPoolTaskScheduler taskScheduler() {
            ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler() {
                @Override
                public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Instant startTime, Duration delay) {
                    return super.scheduleWithFixedDelay(task, Instant.now().plus(Duration.ofDays(365)), delay);
                }

                @Override
                public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, Duration delay) {
                    return super.scheduleWithFixedDelay(task, Instant.now().plus(Duration.ofDays(365)), delay);
                }
            };
            scheduler.setPoolSize(1);
            return scheduler;
        }
    }

    @TestConfiguration
    static class Security {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final String ACC = "100-200001-1";
    static final String REF = "sup_01JZ00000000000000000000L1";
    static final String LOCK = "{\"accountId\":\"100-200001-1\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":500000}}";
    static final String UNLOCK = "{\"stepUpToken\":\"sut_moneylockunlockmoneylockunlockmoneylock\"}";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired MoneyLockUseCase service;
    @MockitoBean CustomerStepUp iam;
    @MockitoBean CoreLiens liens;
    @MockitoBean CoreAccounts core;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_money_lock_audit DISABLE TRIGGER pay_money_lock_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_money_lock, pay_money_lock_audit, pay_idempotency, pay_outbox, pay_step_up_use, pay_alert").update();
        jdbc.sql("ALTER TABLE pay_money_lock_audit ENABLE TRIGGER pay_money_lock_audit_no_truncate").update();
        reset(iam, liens, core);
        when(core.facts("bank-a", ACC)).thenReturn(Optional.of(new AccountFacts(ACC, "C-1001", "SAVINGS", "SGD", "ACTIVE", List.of())));
        when(core.balance("bank-a", ACC)).thenReturn(Optional.of(new AccountBalance(ACC, "C-1001", "SAVINGS", "SGD",
                Money.ofMinor("SGD", 600_000), Money.ofMinor("SGD", 100_000), Instant.parse("2026-12-12T09:00:00Z"))));
        when(liens.place(eq("bank-a"), anyString(), eq(ACC), eq(Money.ofMinor("SGD", 500_000)), eq("STEP_UP"), anyString()))
                .thenReturn(new CoreLiens.Placed("LIN-000001"));
        when(liens.list("bank-a", ACC)).thenReturn(List.of(new CoreLiens.Lien("LIN-000001", "x", Money.ofMinor("SGD", 500_000), "ACTIVE")));
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), eq("MONEY_LOCK_UNLOCK"), anyMap()))
                .thenReturn(new Consumed(REF, "PASSKEY", Instant.parse("2026-12-12T09:05:00Z")));
    }

    static RequestPostProcessor bffFor(String tenant, String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    private ResultActions lock(String key) throws Exception {
        return mvc.perform(post("/api/v1/money-locks").with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(LOCK)).andExpect(openApi().isValid(SPEC));
    }

    private String lockId(String key) throws Exception {
        String json = lock(key).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return com.jayway.jsonpath.JsonPath.read(json, "$.lockId");
    }

    private ResultActions unlock(String tenant, String id, String key) throws Exception {
        return mvc.perform(post("/api/v1/money-locks/" + id + ":request-unlock").with(bffFor(tenant, "C-1001"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON).content(UNLOCK))
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void satishLocksFiveThousandSeesWhatIsAvailableUnlocksAfterTheWaitAndCancels() throws Exception {
        String id = lockId("k-1");
        mvc.perform(get("/api/v1/money-locks").with(bffFor("bank-a", "C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.locks[0].lockId").value(id))
                .andExpect(jsonPath("$.locks[0].balance.amountMinor").value(600_000))
                .andExpect(jsonPath("$.locks[0].availableBalance.amountMinor").value(100_000));

        unlock("bank-a", id, "k-2").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNLOCKING"))
                .andExpect(jsonPath("$.unlockAt").exists());
        assertThat(jdbc.sql("SELECT unlock_auth_ref FROM pay_money_lock").query(String.class).single()).isEqualTo(REF);
        assertThat(jdbc.sql("SELECT authorisation_ref FROM pay_money_lock_audit WHERE action = 'UNLOCK_REQUESTED'")
                .query(String.class).single()).isEqualTo(REF);

        mvc.perform(post("/api/v1/money-locks/" + id + ":cancel-unlock").with(bffFor("bank-a", "C-1001")).header("Idempotency-Key", "k-3"))
                .andExpect(openApi().isValid(SPEC)).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("LOCKED"));
        // Told when it was asked for, once for each time.
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(new Consumed("chl-second", "PASSKEY", Instant.parse("2026-12-12T09:06:00Z"))); // a new code, as each one counts once
        unlock("bank-a", id, "k-4").andExpect(status().isOk());
        assertThat(jdbc.sql("SELECT party_id || '|' || kind || '|' || title || '|' || body FROM pay_alert").query(String.class).list())
                .hasSize(2).containsOnly("C-1001|MONEY_LOCK_UNLOCK_REQUESTED|An unlock of your money was requested|We received a request to unlock S$5,000.00. "
                        + "It unlocks after a waiting time. If this was not you, choose \"Keep it locked\" in Money Lock and contact us.");
        // One lock event, two unlock requests and one cancel, each in the outbox and the audit trail.
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type LIKE 'payments.money-lock.%'").query(Integer.class).single())
                .isEqualTo(4);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_money_lock_audit").query(Integer.class).single()).isEqualTo(4);
    }

    @Test
    void availabilityIsShownWithoutAnyLockAndAfterOne() throws Exception {
        when(liens.list("bank-a", ACC)).thenReturn(List.of());
        mvc.perform(get("/api/v1/money-locks/availability").param("accountId", ACC).with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.balance.amountMinor").value(600_000)).andExpect(jsonPath("$.availableBalance.amountMinor").value(600_000));
        when(liens.list("bank-a", ACC)).thenReturn(List.of(new CoreLiens.Lien("LIN-000001", "x", Money.ofMinor("SGD", 500_000), "ACTIVE")));
        mvc.perform(get("/api/v1/money-locks/availability").param("accountId", ACC).with(bffFor("bank-a", "C-1001")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.availableBalance.amountMinor").value(100_000));
        mvc.perform(get("/api/v1/money-locks/availability").param("accountId", ACC).with(bffFor("bank-a", "C-9999")))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void aReleasedLockCanBeReadByItsOwnerOnlyAndThePolicyShowsTheWait() throws Exception {
        String id = lockId("k-1");
        jdbc.sql("UPDATE pay_money_lock SET status = 'RELEASED'").update();
        mvc.perform(get("/api/v1/money-locks/" + id).with(bffFor("bank-a", "C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("RELEASED"));
        mvc.perform(get("/api/v1/money-locks/" + id).with(bffFor("bank-a", "C-1002"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
        mvc.perform(get("/api/v1/money-locks/" + id).with(bffFor("bank-b", "C-1001"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/money-locks/policy").with(bffFor("bank-a", "C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.unlockWaitHours").value(48));
    }

    @Test
    void aReplayWithTheSameKeyAnswersTheFirstResultAndPlacesOneLien() throws Exception {
        String id = lockId("k-1");
        lock("k-1").andExpect(status().isOk()).andExpect(jsonPath("$.lockId").value(id));
        verify(liens, times(1)).place(anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.any(), anyString(), anyString());
    }

    @Test
    void anUnlockWithoutAnAcceptedStepUpIsRefusedAndTheLockStays() throws Exception {
        String id = lockId("k-1");
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(new Refused("STEP_UP_TOKEN_INVALID"));
        unlock("bank-a", id, "k-2").andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(jdbc.sql("SELECT status FROM pay_money_lock").query(String.class).single()).isEqualTo("LOCKED");
    }

    @Test
    void aSecondTenantSeesNothingAndCannotUnlock() throws Exception {
        String id = lockId("k-1");
        mvc.perform(get("/api/v1/money-locks").with(bffFor("bank-b", "C-1001"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.locks").isEmpty());
        unlock("bank-b", id, "k-2").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("MONEY_LOCK_NOT_FOUND"));
    }

    @Test
    void theAuditTrailIsAppendOnly() throws Exception {
        lockId("k-1");
        assertThatThrownBy(() -> jdbc.sql("UPDATE pay_money_lock_audit SET detail = 'x'").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM pay_money_lock_audit").update()).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.sql("TRUNCATE pay_money_lock_audit").update()).hasMessageContaining("append-only");
    }

    @Test
    void theReleaseJobFreesALockWhoseWaitElapsedUsingTheRecordedProof() throws Exception {
        String id = lockId("k-1");
        unlock("bank-a", id, "k-2").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_money_lock SET unlock_at = now() - interval '1 minute'").update();
        when(liens.release("bank-a", "LIN-000001", "STEP_UP")).thenReturn(true);
        assertThat(service.releaseDue(10)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM pay_money_lock").query(String.class).single()).isEqualTo("RELEASED");
        assertThat(jdbc.sql("SELECT string_agg(action, ',' ORDER BY audit_id) FROM pay_money_lock_audit").query(String.class).single())
                .isEqualTo("LOCKED,UNLOCK_REQUESTED,RELEASE_AUTHORISED,RELEASED");

        // D-102: the customer is told when the money is free, once.
        assertThat(service.releaseDue(10)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.alert.raised.v1'").query(Integer.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT party_id || '|' || kind || '|' || title || '|' || body FROM pay_alert WHERE kind = 'MONEY_LOCK_RELEASED'").query(String.class).single())
                .isEqualTo("C-1001|MONEY_LOCK_RELEASED|Your locked money is available again|The lock on S$5,000.00 has ended. "
                        + "If you did not ask for this, lock it again in Money Lock and contact us.");
    }

    @Test
    void aCancelAfterTheDatabaseClockPassedUnlockAtIsRefusedAndTheReleaseStillRuns() throws Exception {
        String id = lockId("k-1");
        unlock("bank-a", id, "k-2").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_money_lock SET unlock_at = now() - interval '1 second'").update();
        mvc.perform(post("/api/v1/money-locks/" + id + ":cancel-unlock").with(bffFor("bank-a", "C-1001"))
                .header("Idempotency-Key", "k-3").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isConflict());
        assertThat(jdbc.sql("SELECT status FROM pay_money_lock").query(String.class).single()).isEqualTo("UNLOCKING");
        when(liens.release("bank-a", "LIN-000001", "STEP_UP")).thenReturn(true);
        assertThat(service.releaseDue(10)).isEqualTo(1);
    }

    @Test
    void aRowCancelledAfterTheClaimIsNotReleased() throws Exception {
        String id = lockId("k-1");
        unlock("bank-a", id, "k-2").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_money_lock SET unlock_at = now() + interval '2 seconds'").update();
        mvc.perform(post("/api/v1/money-locks/" + id + ":cancel-unlock").with(bffFor("bank-a", "C-1001"))
                .header("Idempotency-Key", "k-3").contentType(MediaType.APPLICATION_JSON)).andExpect(status().isOk());
        assertThat(service.releaseDue(10)).isZero();
        verify(liens, never()).release(anyString(), anyString(), anyString());
        assertThat(jdbc.sql("SELECT status FROM pay_money_lock").query(String.class).single()).isEqualTo("LOCKED");
    }

    @Test
    void aRetryAfterAFailedCoreReleaseWritesOneAuthorisationRow() throws Exception {
        String id = lockId("k-1");
        unlock("bank-a", id, "k-2").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_money_lock SET unlock_at = now() - interval '1 minute'").update();
        when(liens.release("bank-a", "LIN-000001", "STEP_UP")).thenThrow(new CoreAccounts.CoreUnavailable("down", null)).thenReturn(true);
        assertThat(service.releaseDue(10)).isZero();
        jdbc.sql("UPDATE pay_money_lock SET claim_until = NULL").update();
        assertThat(service.releaseDue(10)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_money_lock_audit WHERE action = 'RELEASE_AUTHORISED'").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void theSweeperAdoptsAStuckPlacingRowWhoseLienTheCoreHoldsAndDropsOneItDoesNot() throws Exception {
        jdbc.sql("""
                INSERT INTO pay_money_lock (tenant_id, lock_id, party_id, account_id, currency, amount_minor, status, locked_at)
                VALUES ('bank-a', 'lck_stuck1', 'C-1001', :acc, 'SGD', 500000, 'PLACING', now() - interval '10 minutes')""")
                .param("acc", ACC).update();
        when(liens.list("bank-a", ACC)).thenReturn(List.of(new CoreLiens.Lien("LIN-000009", "lck_stuck1",
                Money.ofMinor("SGD", 500_000), "ACTIVE")));
        assertThat(service.reconcilePlacing(10)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT status || ':' || core_lien_id FROM pay_money_lock").query(String.class).single())
                .isEqualTo("LOCKED:LIN-000009");

        jdbc.sql("DELETE FROM pay_money_lock").update();
        jdbc.sql("""
                INSERT INTO pay_money_lock (tenant_id, lock_id, party_id, account_id, currency, amount_minor, status, locked_at)
                VALUES ('bank-a', 'lck_stuck2', 'C-1001', :acc, 'SGD', 500000, 'PLACING', now() - interval '10 minutes'),
                       ('bank-a', 'lck_fresh', 'C-1002', '100-200002-1', 'SGD', 100, 'PLACING', now())""")
                .param("acc", ACC).update();
        when(liens.list("bank-a", ACC)).thenReturn(List.of());
        assertThat(service.reconcilePlacing(10)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT string_agg(lock_id, ',') FROM pay_money_lock").query(String.class).single()).isEqualTo("lck_fresh");
        assertThat(jdbc.sql("SELECT string_agg(action, ',' ORDER BY audit_id) FROM pay_money_lock_audit").query(String.class).single())
                .isEqualTo("PLACING_ADOPTED,PLACING_ABANDONED");
    }
}
