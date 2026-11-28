package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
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
    static final String A1 = "acc_01JD00000000000000000000A1";
    static final String R1 = "acc_01JD00000000000000000000R1";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox").update();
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
}
