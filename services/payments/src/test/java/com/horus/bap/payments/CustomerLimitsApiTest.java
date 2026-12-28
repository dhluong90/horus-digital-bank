package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.application.port.in.CustomerLimitUseCase;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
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
 * Customer-set lower limits (#300, D-104, D-108). Satish (C-2001) lowers his PayNow daily limit to SGD 200.00 and a SGD 250.00 payment is
 * refused; raising it back needs a step-up and waits; a value above the bank's maximum is refused. The bank's caps and the rule set stay in
 * force: the payment check takes the lowest of the three.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.customer-limits.enabled=true", "payments.customer-limits.apply-interval=PT1H"})
@AutoConfigureMockMvc
class CustomerLimitsApiTest {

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

    /** The apply job is driven by the tests, so the scheduler never fires inside a test. */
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

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    static final String SPEC = "api/openapi.yaml";
    static final String SATISH = "C-2001";
    static final String OTHER = "C-2002";
    static final String REF = "sup_01JZ0000000000000000000L300";
    static final String TOKEN = "sut_customerlimitraisecustomerlimitraise";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired CustomerLimitUseCase service;
    @MockitoBean CustomerStepUp iam;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_customer_limit_audit DISABLE TRIGGER pay_customer_limit_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_customer_limit, pay_customer_limit_audit, pay_bank_limit_cap, pay_limit_counter, pay_limit_reservation, "
                + "pay_idempotency, pay_outbox, pay_step_up_use, pay_alert").update();
        jdbc.sql("ALTER TABLE pay_customer_limit_audit ENABLE TRIGGER pay_customer_limit_audit_no_truncate").update();
        reset(iam);
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), eq("CUSTOMER_LIMIT_RAISE"), anyMap()))
                .thenReturn(new Consumed(REF, "PASSKEY", Instant.parse("2026-12-15T09:05:00Z")));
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

    private ResultActions set(String customer, String key, long amountMinor, String stepUpToken) throws Exception {
        String body = stepUpToken == null
                ? "{\"limit\":{\"currency\":\"SGD\",\"amountMinor\":" + amountMinor + "}}"
                : "{\"limit\":{\"currency\":\"SGD\",\"amountMinor\":" + amountMinor + "},\"stepUpToken\":\"" + stepUpToken + "\"}";
        return mvc.perform(post("/api/v1/customer-limits/SG_P2P:set").with(bffFor("bank-a", customer)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private ResultActions list(String tenant, String customer) throws Exception {
        return mvc.perform(get("/api/v1/customer-limits").with(bffFor(tenant, customer))).andExpect(openApi().isValid(SPEC));
    }

    /** The PayNow rule set allows SGD 5,000.00 a day; the amount is what Satish pays now. */
    private ResultActions payNow(String key, long amountMinor) throws Exception {
        return mvc.perform(post("/api/v1/limit-reservations").with(bffFor("bank-a", SATISH)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"partyId":"%s","limitType":"SG_P2P","paymentId":"pmt_%s","reservationKey":"rk-%s",
                         "amount":{"currency":"SGD","amountMinor":%d},"limit":{"currency":"SGD","amountMinor":500000},
                         "ttlSeconds":900}""".formatted(SATISH, key, key, amountMinor)));
    }

    private void bankCap(long dailyMinor) {
        jdbc.sql("""
                INSERT INTO pay_bank_limit_cap (tenant_id, limit_type, channel, currency, daily_minor, per_payment_minor, change_id,
                    approved_by, approved_at) VALUES ('bank-a', 'SG_P2P', 'ALL', 'SGD', ?, ?, 'bcc_1', 'op-checker', now())""")
                .params(dailyMinor, dailyMinor).update();
    }

    private String audit() {
        return jdbc.sql("SELECT coalesce(string_agg(action, ',' ORDER BY audit_id), '') FROM pay_customer_limit_audit").query(String.class).single();
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    @Test
    void lowerLimitAppliesAtOnceAndARefusesTheNextPaymentAboveIt() throws Exception {
        bankCap(300_000);

        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk()).andExpect(jsonPath("$.limit.amountMinor").value(20_000))
                .andExpect(jsonPath("$.pendingLimit").doesNotExist());

        payNow("p-250", 25_000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("SGD 200.00")));
        payNow("p-150", 15_000).andExpect(status().isCreated());
        payNow("p-60", 6_000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"));

        assertThat(audit()).isEqualTo("LOWERED");
        assertThat(events("payments.customer-limit.lowered.v1")).isEqualTo(1);
        verify(iam, times(0)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void theBankCapStillWinsWhenItIsLowerThanTheCustomerLimit() throws Exception {
        bankCap(15_000);
        set(SATISH, "k-1", 15_000, null).andExpect(status().isOk());
        jdbc.sql("UPDATE pay_bank_limit_cap SET daily_minor = 10000, per_payment_minor = 10000").update();

        payNow("p-120", 12_000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"));
        payNow("p-90", 9_000).andExpect(status().isCreated());
    }

    @Test
    void aValueAboveTheBankMaximumIsRefusedAndNothingChanges() throws Exception {
        bankCap(300_000);

        set(SATISH, "k-1", 400_000, TOKEN).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("LIMIT_ABOVE_BANK_MAXIMUM"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("SGD 3,000.00")));

        assertThat(jdbc.sql("SELECT count(*) FROM pay_customer_limit").query(Integer.class).single()).isZero();
        assertThat(audit()).isEmpty();
        verify(iam, times(0)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
    }

    @Test
    void aRaiseNeedsAStepUpAndWaitsBeforeItCounts() throws Exception {
        bankCap(300_000);
        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk());

        set(SATISH, "k-2", 100_000, null).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        set(SATISH, "k-3", 100_000, TOKEN).andExpect(status().isOk()).andExpect(jsonPath("$.limit.amountMinor").value(20_000))
                .andExpect(jsonPath("$.pendingLimit.amountMinor").value(100_000)).andExpect(jsonPath("$.pendingEffectiveAt").exists());

        // The higher limit does not count yet: SGD 250.00 is still refused.
        payNow("p-250", 25_000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("LIMIT_EXCEEDED"));
        verify(iam).consume(eq("bank-a"), eq(SATISH), anyString(), eq(TOKEN), eq("CUSTOMER_LIMIT_RAISE"),
                eq(Map.of("limitType", "SG_P2P", "currency", "SGD", "amountMinor", "100000")));
        assertThat(audit()).isEqualTo("LOWERED,RAISE_REQUESTED");
        assertThat(jdbc.sql("SELECT pending_auth_ref FROM pay_customer_limit").query(String.class).single()).isEqualTo(REF);
        assertThat(events("payments.customer-limit.raise-requested.v1")).isEqualTo(1);

        // The customer is told at once, while the raise can still be cancelled.
        assertThat(jdbc.sql("SELECT party_id || '|' || kind || '|' || title || '|' || body || '|' || coalesce(amount_minor::text, '-') FROM pay_alert")
                .query(String.class).single()).isEqualTo(SATISH + "|LIMIT_RAISE_REQUESTED|A higher limit was requested|We received a request to raise "
                + "your PayNow limit to S$1,000.00 a day. It starts after a waiting time. "
                + "If this was not you, choose \"Keep my current limit\" in Limits and contact us.|-");
        set(SATISH, "k-3", 100_000, TOKEN).andExpect(status().isOk());
        assertThat(events("payments.alert.raised.v1")).isEqualTo(1);

        // The wait elapses: the next payment already counts the higher limit, before any job has run.
        jdbc.sql("UPDATE pay_customer_limit SET pending_effective_at = now() - interval '1 minute', pending_requested_at = now() - interval '25 hours'")
                .update();
        payNow("p-250b", 25_000).andExpect(status().isCreated());

        assertThat(service.applyDue(10)).isEqualTo(1);
        assertThat(audit()).isEqualTo("LOWERED,RAISE_REQUESTED,RAISE_APPLIED");
        assertThat(events("payments.customer-limit.raise-applied.v1")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT daily_minor || ':' || coalesce(pending_daily_minor::text, '-') FROM pay_customer_limit")
                .query(String.class).single()).isEqualTo("100000:-");
        assertThat(service.applyDue(10)).isZero();

        // The customer is told once that it counts now, without a figure that reads as money moved.
        assertThat(events("payments.alert.raised.v1")).isEqualTo(2);
        assertThat(jdbc.sql("SELECT party_id || '|' || kind || '|' || title || '|' || body || '|' || coalesce(amount_minor::text, '-') FROM pay_alert WHERE kind = 'LIMIT_RAISED'")
                .query(String.class).single()).isEqualTo(SATISH + "|LIMIT_RAISED|Your higher limit has started|Your PayNow limit went up to "
                + "S$1,000.00 a day. If you did not ask for this, lower it in Limits and contact us.|-");
    }

    @Test
    void aRefusedStepUpChangesNothingAndLoweringAgainDropsAWaitingRaise() throws Exception {
        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk());
        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(new Refused("STEP_UP_TOKEN_INVALID"));

        set(SATISH, "k-2", 100_000, TOKEN).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(jdbc.sql("SELECT daily_minor FROM pay_customer_limit").query(Long.class).single()).isEqualTo(20_000L);

        when(iam.consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenReturn(new Consumed(REF, "PASSKEY", Instant.parse("2026-12-15T09:05:00Z")));
        set(SATISH, "k-3", 100_000, TOKEN).andExpect(status().isOk()).andExpect(jsonPath("$.pendingLimit.amountMinor").value(100_000));
        set(SATISH, "k-4", 10_000, null).andExpect(status().isOk()).andExpect(jsonPath("$.limit.amountMinor").value(10_000))
                .andExpect(jsonPath("$.pendingLimit").doesNotExist());

        assertThat(audit()).isEqualTo("LOWERED,RAISE_REQUESTED,RAISE_CANCELLED,LOWERED");
        // Told of the raise that was asked for (#759); a refused step-up, a lower limit and a dropped raise tell nothing.
        assertThat(events("payments.alert.raised.v1")).isEqualTo(1);
        assertThat(jdbc.sql("SELECT kind FROM pay_alert").query(String.class).single()).isEqualTo("LIMIT_RAISE_REQUESTED");
    }

    @Test
    void aStepUpCannotBeUsedForASecondRaise() throws Exception {
        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk());
        set(SATISH, "k-2", 100_000, TOKEN).andExpect(status().isOk());
        set(SATISH, "k-3", 10_000, null).andExpect(status().isOk());

        // iam answers the same authorisation reference again: it was used, so the second raise is refused.
        set(SATISH, "k-4", 150_000, TOKEN).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
    }

    @Test
    void aReplayReturnsTheFirstAnswerAndSpendsTheStepUpOnce() throws Exception {
        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk());
        set(SATISH, "k-2", 100_000, TOKEN).andExpect(status().isOk());
        set(SATISH, "k-2", 100_000, TOKEN).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.pendingLimit.amountMinor").value(100_000));

        verify(iam, times(1)).consume(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        assertThat(audit()).isEqualTo("LOWERED,RAISE_REQUESTED");
    }

    @Test
    void theCustomerCanKeepTheLowerLimitWhileARaiseWaits() throws Exception {
        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk());
        mvc.perform(post("/api/v1/customer-limits/SG_P2P:cancel-raise").with(bffFor("bank-a", SATISH)).header("Idempotency-Key", "c-0"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LIMIT_NO_RAISE_WAITING"));
        set(SATISH, "k-2", 100_000, TOKEN).andExpect(status().isOk());

        mvc.perform(post("/api/v1/customer-limits/SG_P2P:cancel-raise").with(bffFor("bank-a", SATISH)).header("Idempotency-Key", "c-1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.limit.amountMinor").value(20_000))
                .andExpect(jsonPath("$.pendingLimit").doesNotExist());
        assertThat(audit()).isEqualTo("LOWERED,RAISE_REQUESTED,RAISE_CANCELLED");
        assertThat(events("payments.customer-limit.raise-cancelled.v1")).isEqualTo(1);
    }

    @Test
    void theListShowsTheCustomersOwnLimitsOnlyWithTheBankMaximumAndWhatIsUsed() throws Exception {
        bankCap(300_000);
        set(SATISH, "k-1", 20_000, null).andExpect(status().isOk());
        payNow("p-150", 15_000).andExpect(status().isCreated());

        list("bank-a", SATISH).andExpect(status().isOk()).andExpect(jsonPath("$.limits.length()").value(4))
                .andExpect(jsonPath("$.limits[?(@.limitType=='SG_FAMILY_ALLOWANCE')].limitType").exists())
                .andExpect(jsonPath("$.limits[?(@.limitType=='SG_P2P')].limit.amountMinor").value(20_000))
                .andExpect(jsonPath("$.limits[?(@.limitType=='SG_P2P')].bankMaximum.amountMinor").value(300_000))
                .andExpect(jsonPath("$.limits[?(@.limitType=='SG_P2P')].used.amountMinor").value(15_000))
                .andExpect(jsonPath("$.limits[?(@.limitType=='SG_FAST')].limit").doesNotExist());
        // Another customer, and another tenant, see none of it.
        list("bank-a", OTHER).andExpect(jsonPath("$.limits[?(@.limitType=='SG_P2P')].limit").doesNotExist());
        list("bank-b", SATISH).andExpect(jsonPath("$.limits[?(@.limitType=='SG_P2P')].limit").doesNotExist());
    }

    @Test
    void aTypeThatIsNotOfferedIsNotFound() throws Exception {
        mvc.perform(post("/api/v1/customer-limits/NOPE:set").with(bffFor("bank-a", SATISH)).header("Idempotency-Key", "x")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"limit\":{\"currency\":\"SGD\",\"amountMinor\":100}}"))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("LIMIT_TYPE_UNKNOWN"));
    }

    // ---- #641 ----

    private ResultActions payBill(String key, long amountMinor) throws Exception {
        return mvc.perform(post("/api/v1/limit-reservations").with(bffFor("bank-a", SATISH)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"partyId":"%s","limitType":"BILL_PAYMENT","paymentId":"pmt_%s","reservationKey":"rk-%s",
                         "amount":{"currency":"SGD","amountMinor":%d},"limit":{"currency":"SGD","amountMinor":1000000},
                         "ttlSeconds":900}""".formatted(SATISH, key, key, amountMinor)));
    }

    /** Satish's own Bills limit of S$10 refuses a S$20 bill, wherever the row was stored; an own limit under the app's name counts too. */
    @Test
    void theCustomersBillsLimitHoldsUnderEitherStoredName() throws Exception {
        for (String stored : new String[] {"BILL_PAYMENT", "SG_BILL"}) {
            jdbc.sql("DELETE FROM pay_customer_limit").update();
            jdbc.sql("""
                    INSERT INTO pay_customer_limit (tenant_id, party_id, limit_type, currency, daily_minor, updated_at)
                    VALUES ('bank-a', ?, ?, 'SGD', 1000, now())""").params(SATISH, stored).update();
            payBill("b-" + stored, 2_000).andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.detail").value("This payment is over your daily limit of SGD 10.00 for this type of payment. "
                            + "You have SGD 10.00 left today."));
        }
    }

    /** The most a customer can set for Bills is the bank's cap on bills, whichever name the back office stored it under. */
    @Test
    void theBankMaximumOfBillsSeesACapStoredUnderTheOldName() throws Exception {
        bankCap(300_000);
        jdbc.sql("UPDATE pay_bank_limit_cap SET limit_type = 'SG_BILL'").update();

        list("bank-a", SATISH).andExpect(jsonPath("$.limits[?(@.limitType=='BILL_PAYMENT')].bankMaximum.amountMinor").value(300_000));
    }

    /** Every name of the Bills limit sets the one Bills limit; a space around it changes nothing. */
    @Test
    void theOwnBillsLimitIsOneWhicheverNameSetsIt() throws Exception {
        String[] names = {"BILL_PAYMENT", "SG_BILL", " SG_BILL", "BILL_PAYMENT "};
        for (int i = 0; i < names.length; i++) {
            mvc.perform(post("/api/v1/customer-limits/{type}:set", names[i]).with(bffFor("bank-a", SATISH)).header("Idempotency-Key", "k-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"limit\":{\"currency\":\"SGD\",\"amountMinor\":" + (5_000 - i * 1_000) + "}}"))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.limitType").value("BILL_PAYMENT"));
        }
        assertThat(jdbc.sql("SELECT limit_type || ':' || daily_minor FROM pay_customer_limit").query(String.class).list())
                .containsExactly("BILL_PAYMENT:2000");
    }
}
