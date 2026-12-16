package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.adapter.in.kafka.HubEventConsumer;
import com.horus.bap.payments.application.port.in.HubAdvices;
import com.horus.bap.payments.application.service.RecallSendSweeper;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreEntries;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.HubRecalls;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * Returns, recalls, alerts and activity (#318 to #322) against a real PostgreSQL and the OpenAPI contract, with the hub, the core
 * entries and the core accounts replaced at their ports. Tan Wei Ming (C-1001) pays SGD 250.00 to account 0123456789.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "payments.recall.allowed-kinds.OWN_TRANSFER=ACCOUNT", "payments.recall.send-retry.enabled=false",
        "payments.recall.send-retry.max-attempts=3", "payments.recall.send-retry.grace=PT0S"})
@AutoConfigureMockMvc
class M4ApiTest {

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
    static final String P1 = "pmt_01JD00000000000000000000M4";
    static final String LIM = "lim_01JD00000000000000000000M4";
    static final String E2E = "E2E01JD00000000000000000000M4";
    static final String TENANT = "bank-a";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired OrderV2UseCase orders;
    @Autowired HubAdvices advices;
    @Autowired ObjectMapper json;
    @Autowired RecallSendSweeper sweeper;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean CoreAccounts core;
    @MockitoBean CoreEntries entries;
    @MockitoBean HubRecalls recalls;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_recall_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_order_return, pay_recall, pay_recall_audit, pay_alert")
                .update();
        jdbc.sql("ALTER TABLE pay_recall_audit ENABLE TRIGGER ALL").update();
        reset(hub, holds, core, entries, recalls);
        when(core.facts(eq(TENANT), anyString())).thenReturn(Optional.of(new AccountFacts("100-200001-1", "C-1001", "SAVINGS", "SGD",
                "ACTIVE", List.of())));
    }

    static RequestPostProcessor service() {
        return jwt().jwt(j -> j.claim("tenant_id", TENANT)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    /** The BFF acting for a customer. */
    static RequestPostProcessor bffFor(String customer) {
        RequestPostProcessor token = jwt().jwt(j -> j.claim("tenant_id", TENANT)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        return request -> {
            request.addHeader("X-Customer-Id", customer);
            return token.postProcessRequest(request);
        };
    }

    /** An operator who is no customer: the token says so with the marker NONE. */
    static RequestPostProcessor operator(String who) {
        return operator(who, "SCOPE_svc:payments.recall-approve", List.of("NONE"));
    }

    /** An operator token with the given scope and linked-customer claim ({@code null}: no such claim). */
    static RequestPostProcessor operator(String who, String scope, List<String> linkedCustomers) {
        return jwt().jwt(j -> {
            j.claim("tenant_id", TENANT).subject(who).claim("azp", "payments-operator").claim("preferred_username", who)
                    .claim("realm_access", Map.of("roles", List.of("payments-operator")));
            if (linkedCustomers != null) {
                j.claim("linked_customer_id", linkedCustomers);
            }
        }).authorities(new SimpleGrantedAuthority(scope));
    }

    private static String ownTransfer() {
        return """
                {"paymentId":"%s","paymentType":"OWN_TRANSFER","partyId":"C-1001",
                 "debtorAccount":{"accountId":"100-200001-1","name":"Tan Wei Ming"},
                 "amount":{"currency":"SGD","amountMinor":25000},
                 "creditor":{"kind":"ACCOUNT","accountNumber":"0123456789"},
                 "remittance":{"unstructured":"Savings to current"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","endToEndId":"%s"}""".formatted(P1, E2E);
    }

    private ResultActions call(String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + P1 + op).with(service()).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req).andExpect(openApi().isValid(SPEC));
    }

    /** The order is created, authorised and submitted: the hub has it, ACCP. */
    private void routed() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c1").contentType(MediaType.APPLICATION_JSON)
                .content(ownTransfer())).andExpect(status().isCreated());
        call(":validate", "v1", "{\"creditorDisplayName\":\"T** W** M***\"}").andExpect(status().isOk());
        call(":authorise", "a1", "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk());
        when(hub.submit(eq(TENANT), any())).thenReturn(new Acknowledged(new HubUpdate(HubStatus.ACCP, "HUB-77", null, null,
                Instant.now(), 1L, null)));
        call(":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
    }

    private String hubEvent(String id, String status, long sequence, String extra) {
        return """
                {"specversion":"1.0","id":"%s","type":"payment-hub.payment.%s","tenantid":"bank-a","correlationid":"corr-1",
                 "data":{"paymentId":"%s","endToEndId":"%s","hubStatus":"%s","hubReference":"HUB-77","hubSequence":%d,
                 "statusAt":"%s"%s}}""".formatted(id, status.toLowerCase(), P1, E2E, status, sequence, Instant.now(), extra);
    }

    private String settled() throws Exception {
        routed();
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        assertThat(consumer.handle(hubEvent("evt-3", "ACSC", 3, ""))).isTrue();
        return P1;
    }

    private int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
    }

    private String orderStatus() {
        return jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(P1).query(String.class).single();
    }

    // ---- #320: a hub return --------------------------------------------------------------------------------------------

    @Test
    void aReturnAfterSettlementReturnsTheOrderAndAlertsTheCustomerOnce() throws Exception {
        settled();
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        String returned = hubEvent("evt-4", "RETURNED", 4, ",\"returnReference\":\"RTN-HUB-77\",\"reasonCode\":\"CREDITOR_ACCOUNT_CLOSED\"");
        assertThat(consumer.handle(returned)).isTrue();
        assertThat(consumer.handle(returned)).isFalse(); // the same event again changes nothing
        assertThat(orderStatus()).isEqualTo("RETURNED");
        assertThat(count("SELECT count(*) FROM pay_alert WHERE kind = 'PAYMENT_RETURNED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.alert.raised.v1'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.returned.v2'")).isEqualTo(1);
        String body = jdbc.sql("SELECT body FROM pay_alert").query(String.class).single();
        assertThat(body).contains("could not receive it").doesNotContainIgnoringCase("fraud").doesNotContainIgnoringCase("scam");
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].kind").value("PAYMENT_RETURNED")).andExpect(jsonPath("$.data[0].amount.amountMinor").value(25000))
                .andExpect(jsonPath("$.data[0].paymentId").value(P1));
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1002"))).andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void aReturnThatArrivesBeforeTheSettlementIsHeldAndAppliedWhenTheOrderSettles() throws Exception {
        routed();
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        assertThat(consumer.handle(hubEvent("evt-4", "RETURNED", 4, ",\"returnReference\":\"RTN-HUB-77\",\"reasonCode\":\"CREDITOR_ACCOUNT_CLOSED\""))).isTrue(); // recorded, not yet applied
        assertThat(orderStatus()).isEqualTo("ROUTED");
        assertThat(jdbc.sql("SELECT state FROM pay_order_return").query(String.class).single()).isEqualTo("HELD");
        assertThat(count("SELECT count(*) FROM pay_alert")).isZero();

        assertThat(consumer.handle(hubEvent("evt-3", "ACSC", 3, ""))).isTrue();
        assertThat(orderStatus()).isEqualTo("RETURNED");
        assertThat(jdbc.sql("SELECT state FROM pay_order_return").query(String.class).single()).isEqualTo("APPLIED");
        assertThat(count("SELECT count(*) FROM pay_alert WHERE kind = 'PAYMENT_RETURNED'")).isEqualTo(1);
    }

    // ---- #321: money arrives -------------------------------------------------------------------------------------------

    private String credit(String id, String account, String hubReference) {
        return """
                {"specversion":"1.0","id":"%s","type":"payment-hub.credit.received.v1","tenantid":"bank-a","correlationid":"corr-9",
                 "data":{"accountId":"%s","amount":{"currency":"SGD","amountMinor":12000},"hubReference":"%s","hubMessageId":"MSG-1",
                 "counterpartyNameMasked":"T*** W*** M***","bookedAt":"%s"}}""".formatted(id, account, hubReference, Instant.now());
    }

    @Test
    void aCreditAlertsTheOwnerOncePerHubReferenceAndShowsTheMaskedPayer() throws Exception {
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        assertThat(consumer.handle(credit("evt-c1", "100-200001-1", "CR-MSG-1"))).isTrue();
        assertThat(consumer.handle(credit("evt-c2", "100-200001-1", "CR-MSG-1"))).isFalse(); // redelivered with another event id
        assertThat(count("SELECT count(*) FROM pay_alert WHERE kind = 'CREDIT_RECEIVED'")).isEqualTo(1);
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].kind").value("CREDIT_RECEIVED")).andExpect(jsonPath("$.data[0].amount.amountMinor").value(12000))
                .andExpect(jsonPath("$.data[0].counterpartyNameMasked").value("T*** W*** M***"));
    }

    @Test
    void aCreditToAnUnknownAccountIsDroppedWithoutAnAlert() throws Exception {
        when(core.facts(eq(TENANT), eq("NO-SUCH"))).thenReturn(Optional.empty());
        assertThat(new HubEventConsumer(orders, advices, json).handle(credit("evt-c3", "NO-SUCH", "CR-MSG-2"))).isFalse();
        assertThat(count("SELECT count(*) FROM pay_alert")).isZero();
    }

    // ---- #319: a recall ------------------------------------------------------------------------------------------------

    private ResultActions requestRecall(String key, String customer) throws Exception {
        return mvc.perform(post("/api/v1/payment-recalls").with(bffFor(customer)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentId\":\"" + P1 + "\",\"reason\":\"MISTAKE\",\"evidence\":\"I typed the wrong account\"}"))
                .andExpect(openApi().isValid(SPEC));
    }

    private String recallId() {
        return jdbc.sql("SELECT recall_id FROM pay_recall").query(String.class).single();
    }

    private ResultActions decide(String verb, String key, String who, String body) throws Exception {
        return mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":" + verb).with(operator(who)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aCustomerAsksForTheMoneyBackAnOperatorApprovesAndTheHubAnswersAccepted() throws Exception {
        settled();
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Sent("HRC-1"));
        requestRecall("r1", "C-1001").andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("REQUESTED"))
                .andExpect(jsonPath("$.evidence").doesNotExist());
        requestRecall("r1", "C-1001").andExpect(status().isOk()); // a replay returns the first case
        requestRecall("r2", "C-1001").andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RECALL_ALREADY_OPEN"));
        assertThat(count("SELECT count(*) FROM pay_recall")).isEqualTo(1);

        decide("approve", "d0", "C-1001", "{}").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        decide("approve", "d1", "op-mai", "{\"note\":\"checked with the customer\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT")).andExpect(jsonPath("$.checkerId").value("op-mai"));
        decide("approve", "d1", "op-mai", "{\"note\":\"checked with the customer\"}").andExpect(status().isOk());
        verify(recalls, times(1)).request(eq(TENANT), any());
        decide("reject", "d2", "op-mai", "{\"reason\":\"too late\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("RECALL_STATE_CONFLICT"));

        String answer = """
                {"specversion":"1.0","id":"evt-r1","type":"payment-hub.recall.answered.v1","tenantid":"bank-a","correlationid":"corr-7",
                 "data":{"paymentId":"%s","recallId":"HRC-1","answer":"ACCEPTED","answeredAt":"%s"}}""".formatted(P1, Instant.now());
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        assertThat(consumer.handle(answer)).isTrue();
        assertThat(consumer.handle(answer)).isFalse();
        mvc.perform(get("/api/v1/payment-recalls").param("paymentId", P1).with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("ACCEPTED"));
        mvc.perform(get("/api/v1/payment-recalls").param("paymentId", P1).with(bffFor("C-1002"))).andExpect(status().isNotFound());
        assertThat(count("SELECT count(*) FROM pay_recall_audit")).isGreaterThanOrEqualTo(3);
        String events = jdbc.sql("SELECT string_agg(event_type, ',' ORDER BY seq) FROM pay_outbox WHERE event_type LIKE 'payments.recall.%'")
                .query(String.class).single();
        assertThat(events).isEqualTo("payments.recall.requested.v1,payments.recall.approved.v1,payments.recall.sent.v1,payments.recall.accepted.v1");
        assertThat(jdbc.sql("SELECT string_agg(payload::text, '') FROM pay_outbox WHERE event_type LIKE 'payments.recall.%'")
                .query(String.class).single()).doesNotContain("wrong account");
    }

    @Test
    void aRecallIsRefusedBeforeSettlementAndForSomeoneElsesPayment() throws Exception {
        routed();
        requestRecall("r1", "C-1001").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("RECALL_NOT_ALLOWED"));
        requestRecall("r2", "C-1002").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }

    @Test
    void aRecallOlderThanTheWindowIsRefused() throws Exception {
        settled();
        jdbc.sql("UPDATE pay_order SET settled_at = now() - interval '31 days', updated_at = now() - interval '31 days'").update();
        requestRecall("r1", "C-1001").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("RECALL_WINDOW_PASSED"));
    }

    @Test
    void aHubThatCannotBeReachedLeavesTheCaseApprovedAndTheProcessSendsItAgain() throws Exception {
        settled();
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Unavailable("503"), new HubRecalls.Sent("HRC-2"));
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        decide("approve", "d1", "op-mai", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":send").header("Idempotency-Key", "job-1").with(service())).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.status").value("SENT"));
        mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":send").header("Idempotency-Key", "job-1").with(service())).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        verify(recalls, times(2)).request(eq(TENANT), any());
    }

    @Test
    void anOperatorRefusalIsRecordedAndTheHubIsNeverAsked() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        decide("reject", "d1", "op-mai", "{}").andExpect(status().isUnprocessableEntity());
        decide("reject", "d2", "op-mai", "{\"reason\":\"The payee already returned the money\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        verify(recalls, times(0)).request(anyString(), any());
        mvc.perform(get("/api/v1/payment-recalls/queue").param("status", "REJECTED").with(operator("op-mai"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].evidence").value("I typed the wrong account"));
        mvc.perform(get("/api/v1/payment-recalls/queue").param("status", "REJECTED").with(bffFor("C-1001"))).andExpect(status().isForbidden());
    }


    // ---- #319: who may decide (An M1, M2) ---------------------------------------------------------------------------

    @Test
    void anEmployeeWhoIsAlsoTheCustomerCannotApproveTheirOwnRecall() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        String url = "/api/v1/payment-recalls/" + recallId() + ":approve";
        // The token subject is a staff id, not the customer id; the token says this staff member is also customer C-1001.
        mvc.perform(post(url).with(operator("staff-77", "SCOPE_svc:payments.recall-approve", List.of("C-1001"))).header("Idempotency-Key", "e1")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(openApi().isValid(SPEC))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FOUR_EYES_REQUIRED"));
        assertThat(jdbc.sql("SELECT status FROM pay_recall").query(String.class).single()).isEqualTo("REQUESTED");
        verify(recalls, times(0)).request(anyString(), any());
    }

    @Test
    void aTokenThatDoesNotSayWhoTheOperatorIsAlsoIsRefusedNotTrusted() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        String url = "/api/v1/payment-recalls/" + recallId() + ":approve";
        for (List<String> claim : java.util.Arrays.asList(null, List.<String>of())) {
            mvc.perform(post(url).with(operator("staff-78", "SCOPE_svc:payments.recall-approve", claim)).header("Idempotency-Key", "e2")
                    .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(openApi().isValid(SPEC))
                    .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FOUR_EYES_IDENTITY_UNKNOWN"));
        }
        assertThat(jdbc.sql("SELECT status FROM pay_recall").query(String.class).single()).isEqualTo("REQUESTED");
        // An operator linked to some other customer is a different person from the one who asked.
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Sent("HRC-9"));
        mvc.perform(post(url).with(operator("staff-79", "SCOPE_svc:payments.recall-approve", List.of("C-5555"))).header("Idempotency-Key", "e3")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
    }

    @Test
    void aCallBackOperatorWithoutTheRecallScopeCannotReadOrDecideRecallsAndTheRecallScopeIsNoCallBackScope() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        RequestPostProcessor callBackOnly = operator("op-mai", "SCOPE_svc:payments.callback-ops", List.of("NONE"));
        mvc.perform(get("/api/v1/payment-recalls/queue").param("status", "REQUESTED").with(callBackOnly)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/payment-recalls/" + recallId() + "/case").with(callBackOnly)).andExpect(status().isForbidden());
        for (String verb : List.of("approve", "reject")) {
            mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":" + verb).with(callBackOnly).header("Idempotency-Key", "k-" + verb)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}")).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/v1/callback-holds").with(operator("op-mai"))).andExpect(status().isForbidden());
    }

    @Test
    void theProcessScopeThatMayActForACustomerCannotSendAndAProcessTokenCannotAskForACustomer() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        // A token that holds payments.write together with on-behalf is the BFF, not the process.
        mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":send").header("Idempotency-Key", "j1").with(bffFor("C-1001")))
                .andExpect(status().isForbidden());
        // The process token (no on-behalf) names no customer, so it cannot open a case.
        mvc.perform(post("/api/v1/payment-recalls").with(service()).header("Idempotency-Key", "p1").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentId\":\"" + P1 + "\",\"reason\":\"MISTAKE\"}")).andExpect(status().isForbidden());
    }

    @Test
    void recallEvidenceWithMarkupOrTooLongIsRefusedAndNothingIsStored() throws Exception {
        settled();
        for (String bad : List.of("<script>alert(1)</script>", "wrong account \\u200b zero width", "x".repeat(106))) {
            mvc.perform(post("/api/v1/payment-recalls").with(bffFor("C-1001")).header("Idempotency-Key", "ev").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"paymentId\":\"" + P1 + "\",\"reason\":\"MISTAKE\",\"evidence\":\"" + bad + "\"}"))
                    .andExpect(status().isUnprocessableEntity());
        }
        assertThat(count("SELECT count(*) FROM pay_recall")).isZero();
    }

    @Test
    void aHubAnswerNamingAnotherRecallIdIsNotAppliedToTheOpenCaseOfThePayment() throws Exception {
        settled();
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Sent("HRC-1"));
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        decide("approve", "d1", "op-mai", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
        String answer = """
                {"specversion":"1.0","id":"evt-x","type":"payment-hub.recall.answered.v1","tenantid":"bank-a","correlationid":"corr-8",
                 "data":{"paymentId":"%s","recallId":"HRC-OTHER","answer":"ACCEPTED","answeredAt":"%s"}}""".formatted(P1, Instant.now());
        assertThat(new HubEventConsumer(orders, advices, json).handle(answer)).isFalse();
        assertThat(jdbc.sql("SELECT status FROM pay_recall").query(String.class).single()).isEqualTo("SENT");
    }

    // ---- #319: the sweeper for approved recalls the hub has not taken (TR-PAY-RCL-05) ----------------------------------

    private void approvedWhileTheHubIsDown() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        decide("approve", "d1", "op-mai", "{}").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPROVED"));
    }

    private void makeDue() {
        jdbc.sql("UPDATE pay_recall SET next_send_at = now() - interval '1 second', decided_at = now() - interval '1 minute'").update();
    }

    private String recallStatus() {
        return jdbc.sql("SELECT status FROM pay_recall").query(String.class).single();
    }

    @Test
    void theSweeperAsksAgainWhenTheHubComesBackWaitingLongerAfterEachFailureAndSendsOnce() throws Exception {
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Unavailable("503"), new HubRecalls.Unavailable("503"),
                new HubRecalls.Sent("HRC-5"));
        approvedWhileTheHubIsDown();
        assertThat(count("SELECT send_attempts FROM pay_recall")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_recall WHERE next_send_at > now() + interval '50 seconds'")).isEqualTo(1); // base wait 1 minute
        assertThat(sweeper.sweep()).isZero(); // not due yet: the hub is not asked
        verify(recalls, times(1)).request(eq(TENANT), any());

        makeDue();
        assertThat(sweeper.sweep()).isZero(); // the hub is still down
        assertThat(count("SELECT send_attempts FROM pay_recall")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM pay_recall WHERE next_send_at > now() + interval '100 seconds'")).isEqualTo(1); // doubled: 2 minutes

        makeDue();
        assertThat(sweeper.sweep()).isEqualTo(1);
        assertThat(recallStatus()).isEqualTo("SENT");
        assertThat(sweeper.sweep()).isZero(); // a case the hub took is never asked again
        verify(recalls, times(3)).request(eq(TENANT), any());
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.stuck.v1'")).isZero();
    }

    @Test
    void afterTheAllowedAttemptsTheCaseIsStuckOneEventIsPublishedAndTheSweeperLeavesItAlone() throws Exception {
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Unavailable("503"));
        approvedWhileTheHubIsDown(); // attempt 1 of 3
        makeDue();
        sweeper.sweep(); // attempt 2
        makeDue();
        sweeper.sweep(); // attempt 3: out of attempts
        assertThat(count("SELECT count(*) FROM pay_recall WHERE send_stalled_at IS NOT NULL AND status = 'APPROVED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.stuck.v1'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_recall_audit WHERE action = 'SEND_STALLED'")).isEqualTo(1);
        makeDue();
        sweeper.sweep();
        sweeper.sweep();
        verify(recalls, times(3)).request(eq(TENANT), any());
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.stuck.v1'")).isEqualTo(1);
        // An operator can still send it by hand once the hub is back.
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Sent("HRC-6"));
        mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":send").header("Idempotency-Key", "manual").with(service()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
    }

    @Test
    void twoSweepersAtTheSameTimeAskTheHubOnceForACase() throws Exception {
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Unavailable("503")).thenAnswer(inv -> {
            Thread.sleep(300); // a slow hub: the second sweeper arrives while the first is calling it
            return new HubRecalls.Sent("HRC-7");
        });
        approvedWhileTheHubIsDown();
        makeDue();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var a = pool.submit(sweeper::sweep);
            var b = pool.submit(sweeper::sweep);
            assertThat(a.get() + b.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
        assertThat(recallStatus()).isEqualTo("SENT");
        verify(recalls, times(2)).request(eq(TENANT), any()); // the failed first try and one sweep
    }

    // ---- #322: activity and receipts -----------------------------------------------------------------------------------

    @Test
    void activityShowsCoreEntriesJoinedToTheOrderAndAnUnavailableCoreIsNotAnEmptyList() throws Exception {
        settled();
        CoreEntries.Entry debit = new CoreEntries.Entry("ENT-000001", "100-200001-1", "DEBIT", Money.ofMinor("SGD", 25000), "PAYMENT",
                LocalDate.now(), LocalDate.now(), Instant.now(), "HUB-77", E2E, "T*** W*** M***", null, null);
        CoreEntries.Entry credit = new CoreEntries.Entry("ENT-000002", "100-200001-1", "CREDIT", Money.ofMinor("SGD", 900), "OTHER",
                LocalDate.now(), LocalDate.now(), Instant.now().minusSeconds(60), null, null, null, "someone wrote this", "INTEREST DEC");
        when(entries.list(eq(TENANT), eq("C-1001"), eq("100-200001-1"), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new CoreEntries.Page(List.of(debit, credit), null, false, null)));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].payment.paymentId").value(P1))
                .andExpect(jsonPath("$.data[0].payment.status").value("SETTLED"))
                .andExpect(jsonPath("$.data[1].description").value("INTEREST DEC")).andExpect(jsonPath("$.data[1].payment").doesNotExist())
                .andExpect(jsonPath("$.data[1].payerNote").doesNotExist())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Cache-Control", "no-store"));

        when(entries.list(eq(TENANT), eq("C-1001"), eq("100-200001-1"), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenThrow(new CoreAccounts.CoreUnavailable("down", null));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
    }

    @Test
    void anotherCustomerCannotReadMyReceiptAndMineCarriesTheCoreEntry() throws Exception {
        settled();
        CoreEntries.Entry debit = new CoreEntries.Entry("ENT-000001", "100-200001-1", "DEBIT", Money.ofMinor("SGD", 25000), "PAYMENT",
                LocalDate.of(2026, 12, 16), LocalDate.of(2026, 12, 16), Instant.now(), "HUB-77", E2E, null, null, null);
        when(entries.list(eq(TENANT), eq("C-1001"), eq("100-200001-1"), any(), eq("HUB-77"), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new CoreEntries.Page(List.of(debit), null, false, null)));
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.coreEntryId").value("ENT-000001"))
                .andExpect(jsonPath("$.bookingDate").value("2026-12-16")).andExpect(jsonPath("$.hubReference").value("HUB-77"));
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1002"))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND"));
    }
}
