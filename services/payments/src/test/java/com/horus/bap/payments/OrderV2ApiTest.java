package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.payments.adapter.in.kafka.HubEventConsumer;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.StatusAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.Unavailable;
import com.horus.bap.payments.application.port.out.PaymentHub.Unconfirmed;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * Payment Order v2 against a real PostgreSQL and the OpenAPI contract, with the hub replaced (#274). The hub is called once
 * per order; a lost status is found by a query, never by a second submission (D-082).
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class OrderV2ApiTest {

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
    static final String P1 = "pmt_01JD00000000000000000000V1";
    static final String LIM = "lim_01JD00000000000000000000V1";
    static final String E2E = "E2E01JD00000000000000000000V1";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired ObjectMapper json;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean com.horus.bap.payments.application.port.out.CoreAccounts core;

    @BeforeEach
    void clean() {
        // both accounts are his own: the core names him as their owner
        for (String account : java.util.List.of("100-200001-1", "0123456789")) {
            org.mockito.Mockito.when(core.facts("bank-a", account)).thenReturn(java.util.Optional.of(
                    new com.horus.bap.payments.domain.model.AccountFacts(account, "C-1001", "EVERYDAY", "SGD", "ACTIVE", java.util.List.of())));
        }
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox").update();
    }

    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** SGD 250.00 from Tan Wei Ming's savings account to his own current account (OWN_TRANSFER, INSTANT at the hub). */
    static String ownTransfer() {
        return """
                {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                 "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":25000},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                 "remittance":{"unstructured":"Savings to current"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E);
    }

    private ResultActions call(String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + P1 + op).with(service("bank-a")).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    private void authorised() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                        .contentType(MediaType.APPLICATION_JSON).content(ownTransfer()))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("INITIATED"))
                .andExpect(jsonPath("$.debtorAccount.name").doesNotExist())
                .andExpect(jsonPath("$.projectedDailyTotal.amountMinor").value(25000));
        call(":validate", "v1", "{\"creditorDisplayName\":\"T** W** M***\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VALIDATED"));
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("AUTHORISED"));
    }

    private static HubUpdate update(HubStatus s, long sequence) {
        return new HubUpdate(s, "HUB-77", null, null, Instant.parse("2026-12-09T02:00:00Z"), sequence, null);
    }

    private String hubEvent(String id, String status, long sequence) {
        return """
                {"specversion":"1.0","id":"%s","type":"payment-hub.payment.%s","tenantid":"bank-a","correlationid":"corr-1",
                 "data":{"paymentId":"%s","endToEndId":"%s","hubStatus":"%s","hubReference":"HUB-77","hubSequence":%d,
                 "statusAt":"2026-12-09T02:00:05Z"}}""".formatted(id, status.toLowerCase(), P1, E2E, status, sequence);
    }

    private int events(String type) {
        return jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = ?").param(type).query(Integer.class).single();
    }

    @Test
    void ownTransferSettlesThroughHubEventsAndEachEventCountsOnce() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(update(HubStatus.ACCP, 1)));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"))
                .andExpect(jsonPath("$.submission.state").value("ACKNOWLEDGED"))
                .andExpect(jsonPath("$.submission.serviceLevel").value("INSTANT"));

        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().paymentId()).isEqualTo(P1);
        assertThat(sent.getValue().debtorName()).isEqualTo("Tan Wei Ming");
        assertThat(sent.getValue().amount().minorUnits()).isEqualTo(25000);
        assertThat(sent.getValue().validUntil()).isNotNull();

        var consumer = new HubEventConsumer(orders, json);
        assertThat(consumer.handle(hubEvent("evt-3", "ACSC", 3))).isTrue();
        assertThat(consumer.handle(hubEvent("evt-3", "ACSC", 3))).isFalse();
        assertThat(consumer.handle(hubEvent("evt-2", "ACSP", 2))).isFalse();
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service("bank-a"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("SETTLED"))
                .andExpect(jsonPath("$.settledAt").exists());
        assertThat(events("payments.order.settled.v2")).isEqualTo(1);
        assertThat(events("payments.order.completed.v1")).isEqualTo(1);
        assertThat(events("payments.order.authorised.v3")).isEqualTo(1);
    }

    /** #332: the order and its events are stamped by one clock, so no event of Tan Wei Ming's order is older than the order. */
    @Test
    void theOrderIsNeverStampedLaterThanItsFirstEvent() throws Exception {
        authorised();

        Boolean ok = jdbc.sql("SELECT o.created_at <= min(e.created_at) FROM pay_order o JOIN pay_outbox e "
                + "ON e.tenant_id = o.tenant_id AND e.event_key = o.tenant_id || ':' || o.payment_id "
                + "WHERE o.payment_id = ? GROUP BY o.created_at").param(P1).query(Boolean.class).single();
        assertThat(ok).isTrue();
    }

    @Test
    void hubRefusalFailsTheOrderWithTheIsoReason() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Refused("HUB_REJECTED", "Account closed", "AC04", "HUB-78"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.isoReasonCode").value("AC04"));
        assertThat(events("payments.order.failed.v2")).isEqualTo(1);
        assertThat(events("payments.order.rejected.v1")).isEqualTo(1);
    }

    /** #286: Tan Wei Ming's SGD 250.00 is refused by the hub; the limit is released and compensated.v2 goes out once. */
    @Test
    void aFailedOrderIsCompensatedOnceAndReplaysDoNotRepeatIt() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Refused("HUB_REJECTED", "Account closed", "AC04", "HUB-78"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(events("payments.order.compensated.v2")).isEqualTo(1);

        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        new HubEventConsumer(orders, json).handle(hubEvent("evt-9", "RJCT", 9));
        assertThat(events("payments.order.compensated.v2")).isEqualTo(1);
        List<String> order = jdbc.sql("SELECT event_type FROM pay_outbox WHERE event_type LIKE 'payments.order.%.v2' ORDER BY seq")
                .query(String.class).list();
        assertThat(order).endsWith("payments.order.failed.v2", "payments.order.compensated.v2");
        String data = jdbc.sql("SELECT payload->'data' FROM pay_outbox WHERE event_type = 'payments.order.compensated.v2'")
                .query(String.class).single();
        assertThat(json.readTree(data).get("status").asText()).isEqualTo("FAILED");
        assertThat(json.readTree(data).has("previousStatus")).isFalse();
        assertThat(json.readTree(data).get("limitReservationId").asText()).isEqualTo(LIM);
    }

    /** #286: an order rejected before authorisation held nothing, so there is nothing to compensate. */
    @Test
    void anOrderThatHeldNothingIsNotCompensated() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                .contentType(MediaType.APPLICATION_JSON).content(ownTransfer())).andExpect(status().isCreated());
        call(":reject", "r1", "{\"reasonCode\":\"LIMIT_EXCEEDED\",\"reasonMessage\":\"Daily limit reached\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        assertThat(events("payments.order.rejected.v2")).isEqualTo(1);
        assertThat(events("payments.order.compensated.v2")).isZero();
    }

    @Test
    void lostStatusIsRecoveredByAQueryAndNeverResubmitted() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Unconfirmed("read timed out"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORISED"))
                .andExpect(jsonPath("$.submission.state").value("UNCONFIRMED"));
        call(":submit-to-hub", "s2", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_ALREADY_SUBMITTED"));

        when(hub.status("bank-a", E2E)).thenReturn(new StatusAnswer(update(HubStatus.ACSC, 3), true, true));
        call(":query-hub-status", "q1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SETTLED"));
        verify(hub, times(1)).submit(anyString(), any());
    }

    @Test
    void notFoundIsFinalOnlyWhenTheHubSaysSo() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Unconfirmed("read timed out"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk());
        when(hub.status("bank-a", E2E)).thenReturn(new StatusAnswer(update(HubStatus.NOT_FOUND, 0), false, false));
        call(":query-hub-status", "q1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("AUTHORISED"));
        call(":mark-status-unknown", "u1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UNKNOWN"));
        when(hub.status("bank-a", E2E)).thenReturn(new StatusAnswer(update(HubStatus.NOT_FOUND, 0), true, false));
        call(":query-hub-status", "q2", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.reasonCode").value("NOT_RECEIVED_BY_HUB"));
    }

    @Test
    void pendingAtTheHubCannotBeMarkedUnknownAndClearsOnAccept() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(update(HubStatus.PDNG, 1)));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"))
                .andExpect(jsonPath("$.hubPending").value(true));
        call(":mark-status-unknown", "u1", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PAYMENT_STATE_CONFLICT"));
        assertThat(new HubEventConsumer(orders, json).handle(hubEvent("evt-2", "ACCP", 2))).isTrue();
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service("bank-a"))).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.status").value("ROUTED")).andExpect(jsonPath("$.hubPending").value(false));
    }

    @Test
    void submitReplaysOnTheSameKeyAndAnUnavailableHubLetsTheKeyBeRetried() throws Exception {
        authorised();
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Unavailable("connection refused"),
                new Acknowledged(update(HubStatus.ACCP, 1)));
        call(":submit-to-hub", "s1", null).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("HUB_UNAVAILABLE"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.status").value("ROUTED"));
        verify(hub, times(2)).submit(anyString(), any());
        assertThat(events("payments.order.routed.v2")).isEqualTo(1);
    }

    @Test
    void createReplaysAndAnotherTenantDoesNotSeeTheOrder() throws Exception {
        authorised();
        mvc.perform(post("/api/v2/payment-orders").with(service("bank-a")).header("Idempotency-Key", "c1")
                        .contentType(MediaType.APPLICATION_JSON).content(ownTransfer()))
                .andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(openApi().isValid(SPEC));
        mvc.perform(get("/api/v2/payment-orders/" + P1).with(service("bank-b"))).andExpect(status().isNotFound())
                .andExpect(openApi().isValid(SPEC));
        assertThat(events("payments.order.initiated.v2")).isEqualTo(1);
        assertThat(events("payments.order.created.v1")).isEqualTo(1);
    }
}
