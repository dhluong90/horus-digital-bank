package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The order lifecycle API against a real PostgreSQL and the OpenAPI contract. */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        // An hour-long budget window, so the eleven lookups of the rate-limit test never straddle a window boundary
        "payments.proxy-lookup.rate-limit.window=PT1H"})
@AutoConfigureMockMvc
class PaymentsApiTest {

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
    static final String A1 = "100-200001-1";
    static final String R1 = "100-300001-5";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired com.horus.bap.payments.application.port.out.ProxyLookupBudget budget;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_control_audit DISABLE TRIGGER pay_control_audit_no_truncate").update();
        jdbc.sql("TRUNCATE pay_order, pay_payment_control, pay_payment_block, pay_control_audit, pay_kill_switch, pay_kill_switch_change, pay_limit_counter, pay_limit_reservation, pay_proxy_lookup, pay_proxy_lookup_budget, pay_idempotency, pay_outbox").update();
        jdbc.sql("ALTER TABLE pay_control_audit ENABLE TRIGGER pay_control_audit_no_truncate").update();
    }

    /** A service token that also holds the record-mode scope (contract payments:proxy-record). */
    static RequestPostProcessor recorder(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"), new SimpleGrantedAuthority("SCOPE_svc:payments.proxy-record"));
    }

    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    static String order(String paymentId, long minor) {
        return """
                {"paymentId":"%s","paymentType":"INTERNAL_TRANSFER","partyId":"C-1001","debtorAccountId":"%s","creditorAccountId":"%s",
                 "instructedAmount":{"currency":"SGD","amountMinor":%d},"remittanceInformation":"Dinner","uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7"}"""
                .formatted(paymentId, A1, R1, minor);
    }

    static final String P1 = "pmt_01JD0000000000000000000001";
    static final String P2 = "pmt_01JD0000000000000000000002";

    private void create(String key, String paymentId, long minor, long expectedTotal) throws Exception {
        mvc.perform(post("/api/v1/payment-orders").with(service("bank-a")).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(order(paymentId, minor)))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.projectedDailyTotal.amountMinor").value(expectedTotal));
    }

    @Test
    void projectedDailyTotalAddsLiveOrdersAndDropsRejectedOnes() throws Exception {
        create("k1", P1, 300000, 300000);
        create("k2", P2, 250000, 550000);
        mvc.perform(post("/api/v1/payment-orders/" + P2 + ":reject").with(service("bank-a")).header("Idempotency-Key", "k3")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"LIMIT_EXCEEDED\",\"reasonMessage\":\"Daily limit\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("REJECTED"));
        create("k4", "pmt_01JD0000000000000000000003", 100000, 400000);
    }

    @Test
    void sameKeyReturnsTheStoredOrderAndAChangedBodyIsRefused() throws Exception {
        create("k1", P1, 300000, 300000);
        mvc.perform(post("/api/v1/payment-orders").with(service("bank-a")).header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON).content(order(P1, 300000)))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.paymentId").value(P1));
        mvc.perform(post("/api/v1/payment-orders").with(service("bank-a")).header("Idempotency-Key", "k1")
                        .contentType(MediaType.APPLICATION_JSON).content(order(P1, 999)))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Integer.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.created.v1'").query(Integer.class).single())
                .isEqualTo(1);
    }

    @Test
    void completeRecordsHoldAndJournalAndAFinishedOrderCannotBeRejected() throws Exception {
        create("k1", P1, 300000, 300000);
        var body = "{\"holdId\":\"hld_01JD0000000000000000000001\",\"journalId\":\"jnl_01JD0000000000000000000001\"}";
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":complete").with(service("bank-a")).header("Idempotency-Key", "k2")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.journalId").value("jnl_01JD0000000000000000000001"));
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":reject").with(service("bank-a")).header("Idempotency-Key", "k3")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"X\",\"reasonMessage\":\"y\"}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void anotherTenantDoesNotSeeTheOrder() throws Exception {
        create("k1", P1, 300000, 300000);
        mvc.perform(get("/api/v1/payment-orders/" + P1).with(service("bank-b"))).andExpect(status().isNotFound())
                .andExpect(openApi().isValid(SPEC));
        mvc.perform(get("/api/v1/payment-orders/" + P1).with(service("bank-a"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void tokenWithoutScopeIsForbidden() throws Exception {
        mvc.perform(post("/api/v1/payment-orders").with(jwt().jwt(j -> j.claim("tenant_id", "bank-a"))).header("Idempotency-Key", "k1")
                .contentType(MediaType.APPLICATION_JSON).content(order(P1, 1))).andExpect(status().isForbidden());
    }

    @Test
    void createCompleteRejectSupportMvpTypesIdempotentReplayAndStateConflicts() throws Exception {
        String sgInternal = """
                {"paymentId":"%s","paymentType":"SG_INTERNAL_OWN","partyId":"C-1001","debtorAccountId":"%s","creditorAccountId":"%s",
                 "instructedAmount":{"currency":"SGD","amountMinor":50000},"remittanceInformation":"Topup","uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae8"}"""
                .formatted(P1, A1, R1);

        mvc.perform(post("/api/v1/payment-orders").with(service("bank-a")).header("Idempotency-Key", "w82-create-1")
                        .contentType(MediaType.APPLICATION_JSON).content(sgInternal))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.paymentType").value("SG_INTERNAL_OWN"))
                .andExpect(jsonPath("$.status").value("CREATED"));

        // Replay create changes nothing
        mvc.perform(post("/api/v1/payment-orders").with(service("bank-a")).header("Idempotency-Key", "w82-create-1")
                        .contentType(MediaType.APPLICATION_JSON).content(sgInternal))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));

        // Complete and replay complete
        String completeBody = "{\"holdId\":\"hld_01JD0000000000000000000001\",\"journalId\":\"jnl_01JD0000000000000000000001\"}";
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":complete").with(service("bank-a")).header("Idempotency-Key", "w82-comp-1")
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("COMPLETED"));
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":complete").with(service("bank-a")).header("Idempotency-Key", "w82-comp-1")
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.completed.v1'").query(Integer.class).single())
                .isEqualTo(1);

        // Create P2, reject, replay reject, and refuse conflicting complete
        create("w82-create-2", P2, 10000, 10000);
        String rejectBody = "{\"reasonCode\":\"NOT_ELIGIBLE\",\"reasonMessage\":\"Failed eligibility\"}";
        mvc.perform(post("/api/v1/payment-orders/" + P2 + ":reject").with(service("bank-a")).header("Idempotency-Key", "w82-rej-1")
                        .contentType(MediaType.APPLICATION_JSON).content(rejectBody))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.reasonCode").value("NOT_ELIGIBLE"));
        mvc.perform(post("/api/v1/payment-orders/" + P2 + ":reject").with(service("bank-a")).header("Idempotency-Key", "w82-rej-1")
                        .contentType(MediaType.APPLICATION_JSON).content(rejectBody))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.rejected.v1'").query(Integer.class).single())
                .isEqualTo(1);

        mvc.perform(post("/api/v1/payment-orders/" + P2 + ":complete").with(service("bank-a")).header("Idempotency-Key", "w82-comp-2")
                        .contentType(MediaType.APPLICATION_JSON).content(completeBody))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ORDER_STATE_CONFLICT"));
    }

    @Test
    void killSwitchRefusesAllAndEnforcesEtagWithFullAudit() throws Exception {
        mvc.perform(get("/api/v1/payment-controls/C-1001").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.killSwitch").value(false))
                .andExpect(jsonPath("$.allowed").value(true));

        mvc.perform(put("/api/v1/payment-controls/C-1001").with(service("bank-a"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killSwitch\":true,\"reason\":\"Fraud report\"}"))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));

        mvc.perform(put("/api/v1/payment-controls/C-1001").with(service("bank-a")).header("If-Match", "\"9\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killSwitch\":true,\"reason\":\"Fraud report\"}"))
                .andExpect(status().isPreconditionFailed()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));

        mvc.perform(put("/api/v1/payment-controls/C-1001").with(service("bank-a")).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killSwitch\":true,\"reason\":\"Fraud report\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.killSwitch").value(true))
                .andExpect(jsonPath("$.allowed").value(false))
                .andExpect(jsonPath("$.reasonCode").value("DIGITAL_PAYMENTS_FROZEN"));

        mvc.perform(post("/api/v1/payment-controls/C-1001:evaluate").with(service("bank-a"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"INTERNAL_TRANSFER\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("DIGITAL_PAYMENTS_FROZEN"));

        mvc.perform(post("/api/v1/payment-controls/C-1001:evaluate").with(service("bank-a"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"SG_FAST\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("DIGITAL_PAYMENTS_FROZEN"));

        mvc.perform(put("/api/v1/payment-controls/C-1001").with(service("bank-a")).header("If-Match", "\"1\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"killSwitch\":false,\"reason\":\"Verified customer\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.killSwitch").value(false))
                .andExpect(jsonPath("$.allowed").value(true));

        mvc.perform(get("/api/v1/payment-control-audits").with(OperatorTokens.operator("bank-a", "op-maker")).param("partyId", "C-1001"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[0].action").value("KILL_SWITCH_LIFTED"))
                .andExpect(jsonPath("$.data[1].action").value("KILL_SWITCH_ACTIVATED"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type LIKE 'payments.control.%'").query(Integer.class).single())
                .isEqualTo(2);
    }

    @Test
    void operatorBlockAppliesUntilLapseOrLiftAndRequiresFourEyesApproval() throws Exception {
        var maker = OperatorTokens.operator("bank-a", "op-maker");
        var checker = OperatorTokens.operator("bank-a", "op-checker");

        var created = mvc.perform(post("/api/v1/payment-blocks").with(maker).header("Idempotency-Key", "blk-k1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partyId\":\"C-1002\",\"paymentType\":\"SG_P2P\",\"reason\":\"Scam alert\",\"lapseAfterSeconds\":300}"))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andReturn();
        String blockId = com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.blockId");

        // Applies immediately to target payment type, leaves others allowed
        mvc.perform(post("/api/v1/payment-controls/C-1002:evaluate").with(maker)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"SG_P2P\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYMENT_BLOCKED"));
        mvc.perform(post("/api/v1/payment-controls/C-1002:evaluate").with(maker)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"INTERNAL_TRANSFER\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.allowed").value(true));

        // Self-approval refused; four-eyes checker approval succeeds
        mvc.perform(post("/api/v1/payment-blocks/" + blockId + ":approve").with(maker)
                        .header("Idempotency-Key", "blk-app-self").header("If-Match", "\"1\""))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        mvc.perform(post("/api/v1/payment-blocks/" + blockId + ":approve").with(checker)
                        .header("Idempotency-Key", "blk-app-1").header("If-Match", "\"1\""))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(header().string("ETag", "\"2\""))
                .andExpect(jsonPath("$.status").value("APPROVED"));

        // Lapsing an unapproved block frees the party automatically
        var shortBlock = mvc.perform(post("/api/v1/payment-blocks").with(maker).header("Idempotency-Key", "blk-k2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partyId\":\"C-1003\",\"reason\":\"Temporary freeze\",\"lapseAfterSeconds\":60}"))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andReturn();
        String shortId = com.jayway.jsonpath.JsonPath.read(shortBlock.getResponse().getContentAsString(), "$.blockId");

        mvc.perform(post("/api/v1/payment-controls/C-1003:evaluate").with(maker)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"SG_FAST\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PAYMENT_BLOCKED"));

        jdbc.sql("UPDATE pay_payment_block SET expires_at = now() - interval '1 second' WHERE tenant_id = 'bank-a' AND block_id = ?")
                .param(shortId).update();

        mvc.perform(post("/api/v1/payment-controls/C-1003:evaluate").with(maker)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentType\":\"SG_FAST\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.allowed").value(true));
        mvc.perform(get("/api/v1/payment-blocks/" + shortId).with(maker))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("LAPSED"));

        // Audit entries capture block creation, approval, and lapse
        mvc.perform(get("/api/v1/payment-control-audits").with(maker))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(4));
    }

    @Test
    void concurrentLimitReservesNeverExceedLimitAndReleaseByKeyFreesOnce() throws Exception {
        String req1 = """
                {"partyId":"C-1001","limitType":"SG_P2P","paymentId":"%s","reservationKey":"pmt_1:pay-limit-check-v1:counter:1",
                 "amount":{"currency":"SGD","amountMinor":60000},"limit":{"currency":"SGD","amountMinor":100000},"ttlSeconds":900}"""
                .formatted(P1);
        String req2 = """
                {"partyId":"C-1001","limitType":"SG_P2P","paymentId":"%s","reservationKey":"pmt_2:pay-limit-check-v1:counter:1",
                 "amount":{"currency":"SGD","amountMinor":60000},"limit":{"currency":"SGD","amountMinor":100000},"ttlSeconds":900}"""
                .formatted(P2);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> f1 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return mvc.perform(post("/api/v1/limit-reservations").with(service("bank-a")).header("Idempotency-Key", "lim-race-1")
                                .contentType(MediaType.APPLICATION_JSON).content(req1))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> f2 = pool.submit(() -> {
                ready.countDown();
                go.await();
                return mvc.perform(post("/api/v1/limit-reservations").with(service("bank-a")).header("Idempotency-Key", "lim-race-2")
                                .contentType(MediaType.APPLICATION_JSON).content(req2))
                        .andReturn().getResponse().getStatus();
            });
            ready.await();
            go.countDown();
            List<Integer> statuses = List.of(f1.get(), f2.get());
            assertThat(statuses).containsExactlyInAnyOrder(201, 422);
        } finally {
            pool.shutdownNow();
        }

        // Counter total must never exceed 60000 (the single winning 600.00 reservation)
        mvc.perform(get("/api/v1/limit-counters").with(service("bank-a")).param("partyId", "C-1001").param("limitType", "SG_P2P"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(60000));

        // Additional reserve with 40000 fits exactly up to 100000 and exposes expiresAt
        String req3 = """
                {"partyId":"C-1001","limitType":"SG_P2P","reservationKey":"pmt_3:pay-limit-check-v1:counter:1",
                 "amount":{"currency":"SGD","amountMinor":40000},"limit":{"currency":"SGD","amountMinor":100000},"ttlSeconds":900}""";
        mvc.perform(post("/api/v1/limit-reservations").with(service("bank-a")).header("Idempotency-Key", "lim-fit-3")
                        .contentType(MediaType.APPLICATION_JSON).content(req3))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RESERVED"))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(100000))
                .andExpect(jsonPath("$.expiresAt").isNotEmpty());

        // Release by key frees 40000 once; repeating with another key changes nothing
        mvc.perform(post("/api/v1/limit-reservations:release-by-key").with(service("bank-a")).header("Idempotency-Key", "lim-rel-1")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reservationKey\":\"pmt_3:pay-limit-check-v1:counter:1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(60000));

        mvc.perform(post("/api/v1/limit-reservations:release-by-key").with(service("bank-a")).header("Idempotency-Key", "lim-rel-2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reservationKey\":\"pmt_3:pay-limit-check-v1:counter:1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(60000));

        // Expired reservations drop out on next reserve
        jdbc.sql("UPDATE pay_limit_reservation SET expires_at = now() - interval '1 second' WHERE tenant_id = 'bank-a' AND status = 'RESERVED'")
                .update();
        String req4 = """
                {"partyId":"C-1001","limitType":"SG_P2P","reservationKey":"pmt_4:pay-limit-check-v1:counter:1",
                 "amount":{"currency":"SGD","amountMinor":90000},"limit":{"currency":"SGD","amountMinor":100000},"ttlSeconds":900}""";
        mvc.perform(post("/api/v1/limit-reservations").with(service("bank-a")).header("Idempotency-Key", "lim-after-exp")
                        .contentType(MediaType.APPLICATION_JSON).content(req4))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(90000));
    }

    @Test
    void releaseLimitByIdFreesOnceRepeatChangesNothingAndUnknownKeyIsNoop() throws Exception {
        String req1 = """
                {"partyId":"C-1001","limitType":"SG_FAST","reservationKey":"pmt_11:pay-limit-check-v1:counter:1",
                 "amount":{"currency":"SGD","amountMinor":25000},"limit":{"currency":"SGD","amountMinor":100000},"ttlSeconds":900}""";
        String req2 = """
                {"partyId":"C-1001","limitType":"SG_FAST","reservationKey":"pmt_12:pay-limit-check-v1:counter:1",
                 "amount":{"currency":"SGD","amountMinor":15000},"limit":{"currency":"SGD","amountMinor":100000},"ttlSeconds":900}""";

        var r1 = mvc.perform(post("/api/v1/limit-reservations").with(service("bank-a")).header("Idempotency-Key", "lim-id-1")
                        .contentType(MediaType.APPLICATION_JSON).content(req1))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andReturn();
        String resId1 = com.jayway.jsonpath.JsonPath.read(r1.getResponse().getContentAsString(), "$.reservationId");

        mvc.perform(post("/api/v1/limit-reservations").with(service("bank-a")).header("Idempotency-Key", "lim-id-2")
                        .contentType(MediaType.APPLICATION_JSON).content(req2))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(40000));

        // Release by reservationId frees 25000 once -> counter becomes 15000
        mvc.perform(post("/api/v1/limit-reservations/" + resId1 + ":release").with(service("bank-a")).header("Idempotency-Key", "rel-by-id-1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.reservationId").value(resId1))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(15000));

        // Repeating release with a new Idempotency-Key and by key changes nothing
        mvc.perform(post("/api/v1/limit-reservations/" + resId1 + ":release").with(service("bank-a")).header("Idempotency-Key", "rel-by-id-2"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(15000));

        mvc.perform(post("/api/v1/limit-reservations:release-by-key").with(service("bank-a")).header("Idempotency-Key", "rel-same-key")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reservationKey\":\"pmt_11:pay-limit-check-v1:counter:1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.reservedTotal.amountMinor").value(15000));

        // Unknown reservationKey is a no-op; unknown reservationId is 404
        mvc.perform(post("/api/v1/limit-reservations:release-by-key").with(service("bank-a")).header("Idempotency-Key", "rel-unknown-key")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reservationKey\":\"pmt_missing:pay-limit-check-v1:counter:1\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("NOOP"));

        mvc.perform(post("/api/v1/limit-reservations/lim_01JD0000000000000000999999:release").with(service("bank-a"))
                        .header("Idempotency-Key", "rel-unknown-id"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("LIMIT_RESERVATION_NOT_FOUND"));
    }

    @Test
    void authorisePublishesOnceAcrossRepeatsAndRejectsTerminalOrders() throws Exception {
        create("auth-create-1", P1, 25000, 25000);

        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":authorise").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-1").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.authorisedAt").isNotEmpty())
                .andExpect(jsonPath("$.authorisationRef").doesNotExist());

        // Repeated call with same key replays, and a distinct key also publishes no second event
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":authorise").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-1").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));

        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":authorise").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-2").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.authorisedAt").isNotEmpty());

        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.authorised.v1' AND event_key = ?")
                .param("bank-a:" + P1).query(Integer.class).single()).isEqualTo(1);

        // Wrong tenant gets 404; terminal REJECTED order gets 409 conflict
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":authorise").with(service("bank-b"))
                        .header("Idempotency-Key", "auth-other-tenant").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC));

        create("auth-create-2", P2, 10000, 35000);
        mvc.perform(post("/api/v1/payment-orders/" + P2 + ":reject").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-rej")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"LIMIT_EXCEEDED\",\"reasonMessage\":\"Too high\"}"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
        mvc.perform(post("/api/v1/payment-orders/" + P2 + ":authorise").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-on-rejected").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("ORDER_STATE_CONFLICT"));
    }

    @Test
    void v1AuthoriseRefusesACallerSuppliedReferenceAndAnOrderWaitingForStepUp() throws Exception {
        // #381 S3: a holder of payments:write cannot authorise Satish's S$250 order with a made-up reference.
        create("auth-create-3", P1, 25000, 25000);
        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":request-authorisation").with(service("bank-a"))
                        .header("Idempotency-Key", "req-auth-3"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING_AUTH"));

        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":authorise").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-forged").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authorisationRef\":\"chg_01JD0000000000000000000001\",\"authMethod\":\"APP_BIOMETRIC\"}"))
                .andExpect(status().isUnprocessableContent()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("AUTHORISATION_REF_NOT_ACCEPTED"));

        mvc.perform(post("/api/v1/payment-orders/" + P1 + ":authorise").with(service("bank-a"))
                        .header("Idempotency-Key", "auth-empty").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnprocessableContent()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));

        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.authorised.v1'")
                .query(Integer.class).single()).isZero();
    }

    @Test
    void theEleventhLookupOfOnePartyInAMinuteIsRefusedWithRetryAfterAndNoEcho() throws Exception {
        // #364: ten lookups a minute per party per tenant (payments.proxy-lookup.rate-limit defaults)
        jdbc.sql("TRUNCATE pay_proxy_lookup_budget").update();
        for (int i = 1; i <= 10; i++) {
            mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-budget-" + i)
                            .contentType(MediaType.APPLICATION_JSON).content("""
                                    {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591234567","payeeNameMasked":"TAN W** M***"}"""))
                    .andExpect(status().isCreated());
        }
        var refused = mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-budget-11")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591234567","payeeNameMasked":"TAN W** M***"}"""))
                .andExpect(status().isTooManyRequests()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_RATE_LIMITED"))
                .andExpect(header().exists("Retry-After"))
                .andReturn();
        String body = refused.getResponse().getContentAsString();
        org.assertj.core.api.Assertions.assertThat(body).doesNotContain("+6591234567", "TAN W", "C-1001");
        org.assertj.core.api.Assertions.assertThat(Long.parseLong(refused.getResponse().getHeader("Retry-After"))).isBetween(1L, 3600L);

        // Another party of the same tenant, and the same party id in another tenant, still have their budget
        mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-budget-other")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"partyId":"C-2002","proxyType":"MOBILE","proxyValue":"+6591234567"}"""))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-b")).header("Idempotency-Key", "pxl-budget-b")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591234567"}"""))
                .andExpect(status().isCreated());

        // A lookup made without ttlSeconds or expiresAt lives for the configured 15 minutes
        var created = mvc.perform(get("/api/v1/proxy-lookups/" + jdbc.sql(
                        "SELECT lookup_id FROM pay_proxy_lookup WHERE tenant_id = 'bank-b'").query(String.class).single())
                        .with(service("bank-b")))
                .andExpect(status().isOk()).andReturn();
        java.time.Instant createdAt = java.time.Instant.parse(com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.createdAt"));
        java.time.Instant expiresAt = java.time.Instant.parse(com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.expiresAt"));
        org.assertj.core.api.Assertions.assertThat(java.time.Duration.between(createdAt, expiresAt).toSeconds()).isBetween(899L, 900L);
    }

    @Test
    void concurrentLookupsOfOnePartyAreEachCountedOnceAndAnOlderWindowNeverResetsANewerOne() throws Exception {
        java.time.Instant window = java.time.Instant.parse("2026-12-09T09:00:00Z");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            var counts = new java.util.concurrent.ConcurrentLinkedQueue<Integer>();
            var futures = new java.util.ArrayList<java.util.concurrent.Future<?>>();
            for (int i = 0; i < 40; i++) {
                futures.add(pool.submit(() -> counts.add(budget.recordAttempt("bank-a", "C-1001", window))));
            }
            for (var f : futures) {
                f.get();
            }
            org.assertj.core.api.Assertions.assertThat(counts).hasSize(40).doesNotHaveDuplicates()
                    .allSatisfy(c -> org.assertj.core.api.Assertions.assertThat(c).isBetween(1, 40));
        } finally {
            pool.shutdown();
        }
        org.assertj.core.api.Assertions.assertThat(budget.recordAttempt("bank-a", "C-1001", window.plusSeconds(60))).isEqualTo(1);
        org.assertj.core.api.Assertions.assertThat(budget.recordAttempt("bank-a", "C-1001", window)).isEqualTo(2);
        org.assertj.core.api.Assertions.assertThat(budget.recordAttempt("bank-b", "C-1001", window)).isEqualTo(1);
    }

    @Test
    void proxyLookupStoresConfirmsOnceAndRejectsRepeatExpiryOrUnknown() throws Exception {
        String createBody = """
                {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591112222",
                 "bankCode":"DBSSSGSG","accountNumber":"7171-998877-01","payeeNameMasked":"TAN W** M***","onUs":false,"ttlSeconds":300}""";

        // Record mode stores caller-asserted payee data: a plain write token is refused (#290)
        mvc.perform(post("/api/v1/proxy-lookups").with(service("bank-a")).header("Idempotency-Key", "pxl-create-noscope")
                        .contentType(MediaType.APPLICATION_JSON).content(createBody))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));

        // A caller-set expiry beyond 24 hours would keep a stale name check alive (#290)
        mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-create-2099")
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"partyId":"C-1001","proxyType":"MOBILE","proxyValue":"+6591112222","onUs":false,
                                 "expiresAt":"2099-01-01T00:00:00Z"}"""))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));

        var created = mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-create-1")
                        .contentType(MediaType.APPLICATION_JSON).content(createBody))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.proxyType").value("MOBILE"))
                .andExpect(jsonPath("$.payeeNameMasked").value("TAN W** M***"))
                .andReturn();
        String lookupId = com.jayway.jsonpath.JsonPath.read(created.getResponse().getContentAsString(), "$.lookupId");

        // Idempotent replay on create returns 200 with Idempotency-Replayed
        mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-create-1")
                        .contentType(MediaType.APPLICATION_JSON).content(createBody))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.lookupId").value(lookupId));

        // Read by id and check tenant isolation
        mvc.perform(get("/api/v1/proxy-lookups/" + lookupId).with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(get("/api/v1/proxy-lookups/" + lookupId).with(service("bank-b")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_NOT_FOUND"));

        // Confirm once succeeds
        mvc.perform(post("/api/v1/proxy-lookups/" + lookupId + ":confirm").with(service("bank-a"))
                        .header("Idempotency-Key", "pxl-confirm-1"))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.confirmedAt").isNotEmpty());

        // Same key replays; new key returns 409 PROXY_LOOKUP_ALREADY_CONFIRMED
        mvc.perform(post("/api/v1/proxy-lookups/" + lookupId + ":confirm").with(service("bank-a"))
                        .header("Idempotency-Key", "pxl-confirm-1"))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));

        mvc.perform(post("/api/v1/proxy-lookups/" + lookupId + ":confirm").with(service("bank-a"))
                        .header("Idempotency-Key", "pxl-confirm-2"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_ALREADY_CONFIRMED"));

        // Unknown id or wrong tenant returns 404 PROXY_LOOKUP_NOT_FOUND
        mvc.perform(post("/api/v1/proxy-lookups/" + lookupId + ":confirm").with(service("bank-b"))
                        .header("Idempotency-Key", "pxl-confirm-other"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_NOT_FOUND"));

        mvc.perform(post("/api/v1/proxy-lookups/pxl_01JD0000000000000000999999:confirm").with(service("bank-a"))
                        .header("Idempotency-Key", "pxl-confirm-missing"))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_NOT_FOUND"));

        // Expired lookup returns 409 PROXY_LOOKUP_EXPIRED
        var expiring = mvc.perform(post("/api/v1/proxy-lookups").with(recorder("bank-a")).header("Idempotency-Key", "pxl-create-2")
                        .contentType(MediaType.APPLICATION_JSON).content(createBody))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andReturn();
        String expiredId = com.jayway.jsonpath.JsonPath.read(expiring.getResponse().getContentAsString(), "$.lookupId");
        jdbc.sql("UPDATE pay_proxy_lookup SET expires_at = now() - interval '1 second' WHERE tenant_id = 'bank-a' AND lookup_id = ?")
                .param(expiredId).update();

        mvc.perform(get("/api/v1/proxy-lookups/" + expiredId).with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("EXPIRED"));

        mvc.perform(post("/api/v1/proxy-lookups/" + expiredId + ":confirm").with(service("bank-a"))
                        .header("Idempotency-Key", "pxl-confirm-expired"))
                .andExpect(status().isConflict()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("PROXY_LOOKUP_EXPIRED"));
    }

    /** #400: the payments BFF holds the customer-facing scopes only; they open the customer endpoints and nothing else. */
    @Test
    void theBffCustomerScopesOpenCustomerEndpointsAndNotOrdersOrAccountFacts() throws Exception {
        RequestPostProcessor bff = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.customer.read"), new SimpleGrantedAuthority("SCOPE_svc:payments.customer.write"));
        mvc.perform(get("/api/v1/fast-participants").with(bff)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/accounts/100-200001-1/facts").with(bff)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/payment-orders/pmt_01JD00000000000000000000X1").with(bff)).andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/payment-orders").with(bff).header("Idempotency-Key", "bff-scope-1").contentType(MediaType.APPLICATION_JSON)
                        .content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void fastParticipantsExposeSeededSingaporeBanksAndRejectUnknownBankCode() throws Exception {
        mvc.perform(get("/api/v1/fast-participants").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(8))
                .andExpect(jsonPath("$.data[*].bankCode").value(org.hamcrest.Matchers.containsInAnyOrder(
                        "DBSSSGSG", "OCBCSGSG", "UOVBSGSG", "SCBLSGSG", "HSBCSGSG", "CITISGSG", "MBBESGSG", "HORUSSGSG")));

        mvc.perform(get("/api/v1/fast-participants/DBSSSGSG").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.bankCode").value("DBSSSGSG"))
                .andExpect(jsonPath("$.bic").value("DBSSSGSG"))
                .andExpect(jsonPath("$.accountFormatRegex").isNotEmpty())
                .andExpect(jsonPath("$.minLength").value(9))
                .andExpect(jsonPath("$.maxLength").value(16))
                .andExpect(jsonPath("$.active").value(true));

        mvc.perform(get("/api/v1/fast-participants/UNKNOWN1").with(service("bank-a")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("FAST_PARTICIPANT_NOT_FOUND"));
    }

    @Test
    void billersExposeSeededOnusAndFastSettlementModesAndRejectUnknownBiller() throws Exception {
        mvc.perform(get("/api/v1/billers").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data.length()").value(3));

        mvc.perform(get("/api/v1/billers/SP-SERVICES").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.billerCode").value("SP-SERVICES"))
                .andExpect(jsonPath("$.settlementMode").value("ONUS"))
                .andExpect(jsonPath("$.settlementBankCode").value("HORUSSGSG"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mvc.perform(get("/api/v1/billers/SINGTEL").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.billerCode").value("SINGTEL"))
                .andExpect(jsonPath("$.settlementMode").value("FAST"))
                .andExpect(jsonPath("$.settlementBankCode").value("DBSSSGSG"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));

        mvc.perform(get("/api/v1/billers/IRAS").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.billerCode").value("IRAS"))
                .andExpect(jsonPath("$.settlementMode").value("FAST"))
                .andExpect(jsonPath("$.settlementBankCode").value("OCBCSGSG"));

        mvc.perform(get("/api/v1/billers/UNKNOWN").with(service("bank-a")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("BILLER_NOT_FOUND"));

        mvc.perform(get("/api/v1/billers/SP-SERVICES").with(service("bank-b")))
                .andExpect(status().isNotFound()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("BILLER_NOT_FOUND"));
    }
}
