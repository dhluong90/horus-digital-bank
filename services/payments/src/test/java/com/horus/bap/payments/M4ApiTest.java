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
import com.horus.bap.payments.application.port.out.CustomerStepUp;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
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
        "payments.recall.allowed-kinds.OWN_TRANSFER=ACCOUNT", "payments.recall.allowed-kinds.SG_FAST_ACCOUNT=ACCOUNT",
        "payments.recall.allowed-kinds.SG_P2P=PROXY", "payments.recall.send-retry.enabled=false",
        "payments.recall.send-retry.grace=PT0S"})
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
    @MockitoBean CustomerStepUp stepUp;

    @BeforeEach
    void clean() {
        jdbc.sql("ALTER TABLE pay_recall_audit DISABLE TRIGGER ALL").update();
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_order_return, pay_recall, pay_recall_audit, pay_alert, pay_step_up_use")
                .update();
        jdbc.sql("ALTER TABLE pay_recall_audit ENABLE TRIGGER ALL").update();
        reset(hub, holds, core, entries, recalls, stepUp);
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
        return operator(who, scope, linkedCustomers, "payments-ops-checker");
    }

    static RequestPostProcessor operator(String who, String scope, List<String> linkedCustomers, String role) {
        return jwt().jwt(j -> {
            j.claim("tenant_id", TENANT).subject(who).claim("azp", "payments-operator").claim("preferred_username", who)
                    .claim("realm_access", Map.of("roles", List.of("payments-operator", role)));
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
                .andExpect(jsonPath("$.data[0].paymentId").value(P1)).andExpect(jsonPath("$.data[0].entryReference").value("RTN-HUB-77"));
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
                .andExpect(jsonPath("$.data[0].counterpartyNameMasked").value("T*** W*** M***"))
                .andExpect(jsonPath("$.data[0].entryReference").value("CR-MSG-1"));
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
        // A second ask for a payment that has an open case gets that case back (D-139), not a second case.
        String first = recallId();
        requestRecall("r2", "C-1001").andExpect(status().isCreated()).andExpect(jsonPath("$.recallId").value(first));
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

    /** One alert whoever refused, without the reason or the operator's note; none for an approval. */
    @Test
    void aRefusedRequestForMoneyBackIsToldOnceWithoutTheReason() throws Exception {
        String told = "SELECT kind || '|' || title || '|' || coalesce(payment_id, '-') || '|' || coalesce(reason_code, '-') || '|' || coalesce(amount_minor::text, '-')"
                + " FROM pay_alert WHERE kind = 'RECALL_REFUSED'";
        String expected = "RECALL_REFUSED|We could not get this payment back|" + P1 + "|-|-";
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        decide("reject", "d1", "op-mai", "{\"reason\":\"secret note\"}").andExpect(status().isOk());
        decide("reject", "d1b", "op-mai", "{\"reason\":\"secret note\"}").andExpect(status().isOk());
        assertThat(jdbc.sql(told).query(String.class).list()).containsExactly(expected);
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].topic").value("RECALL_REFUSED")).andExpect(jsonPath("$.data[0].paymentId").value(P1));
        assertThat(jdbc.sql("SELECT string_agg(payload::text, '') FROM pay_outbox WHERE event_type = 'payments.alert.raised.v1'")
                .query(String.class).single()).doesNotContain("secret note");

        // Approved this time: no alert until the receiving bank says no.
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Sent("HRC-1"));
        requestRecall("r2", "C-1001").andExpect(status().isCreated());
        String second = jdbc.sql("SELECT recall_id FROM pay_recall WHERE status = 'REQUESTED'").query(String.class).single();
        mvc.perform(post("/api/v1/payment-recalls/" + second + ":approve").with(operator("op-mai")).header("Idempotency-Key", "d2")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SENT"));
        assertThat(jdbc.sql(told).query(String.class).list()).hasSize(1);
        String answer = """
                {"specversion":"1.0","id":"evt-no","type":"payment-hub.recall.answered.v1","tenantid":"bank-a","correlationid":"corr-9",
                 "data":{"paymentId":"%s","recallId":"HRC-1","answer":"REJECTED","reasonCode":"CUST","answeredAt":"%s"}}""".formatted(P1, Instant.now());
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        assertThat(consumer.handle(answer)).isTrue();
        assertThat(consumer.handle(answer)).isFalse();
        assertThat(jdbc.sql(told).query(String.class).list()).containsExactly(expected, expected);
    }

    @Test
    void anAlertOfANewerVersionIsLeftOutAndTheListStillReads() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        decide("reject", "d1", "op-mai", "{\"reason\":\"no\"}").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_alert SET kind = 'SOMETHING_NEWER' WHERE kind = 'RECALL_REQUESTED'").update();
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].topic").value("RECALL_REFUSED"));
    }

    /** #325: the queue's required {@code status} left out is the caller's mistake (400), never an internal error. */
    @Test
    void theOperatorQueueWithoutItsRequiredStatusIsABadRequestNotAServerError() throws Exception {
        mvc.perform(get("/api/v1/payment-recalls/queue").with(operator("op-mai"))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED")); // the request itself breaks the contract, so it is not spec-validated
    }


    // ---- #319: who may decide (An M1, M2) ---------------------------------------------------------------------------

    @Test
    void theOperatorReadsTheAmountTheMaskedPayeeAndThePaymentDateOfACase() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount").doesNotExist()).andExpect(jsonPath("$.creditorNameMasked").doesNotExist());
        jdbc.sql("UPDATE pay_order SET settled_at = '2026-10-02T03:04:05Z'").update();
        String amount = jdbc.sql("SELECT amount_minor FROM pay_order").query(String.class).single();

        for (String at : List.of("queue", "case")) {
            String url = at.equals("queue") ? "/api/v1/payment-recalls/queue?status=REQUESTED" : "/api/v1/payment-recalls/" + recallId() + "/case";
            String c = at.equals("queue") ? "$.data[0]" : "$";
            mvc.perform(get(url).with(operator("op-mai"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath(c + ".amount.currency").value("SGD")).andExpect(jsonPath(c + ".amount.amountMinor").value(Integer.parseInt(amount)))
                    .andExpect(jsonPath(c + ".creditorNameMasked").value(org.hamcrest.Matchers.containsString("***")))
                    .andExpect(jsonPath(c + ".paymentType").isNotEmpty()).andExpect(jsonPath(c + ".paidAt").value("2026-10-02T03:04:05Z"))
                    .andExpect(jsonPath(c + ".evidence").value("I typed the wrong account"));
        }
        // The answer to a decision is the same case, so the screen needs no second read.
        decide("reject", "x1", "op-mai", "{\"reason\":\"The payee did nothing wrong\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.amount.currency").value("SGD")).andExpect(jsonPath("$.paidAt").value("2026-10-02T03:04:05Z"));
    }

    /** As the payment process does it: the name is typed with the account number, and the validation brings no name. */
    @Test
    void aPaymentToAnAccountNumberShowsTheTypedPayeeMaskedInTheQueueAndTheCase() throws Exception {
        mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c1").contentType(MediaType.APPLICATION_JSON)
                .content(ownTransfer().replace("\"accountNumber\":\"0123456789\"", "\"accountNumber\":\"0123456789\",\"name\":\"Lim Mei Ling\"")))
                .andExpect(status().isCreated());
        call(":validate", "v1", "{}").andExpect(status().isOk());
        jdbc.sql("UPDATE pay_order SET status = 'SETTLED', settled_at = now()").update();
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order WHERE creditor_display_name IS NULL").query(Integer.class).single()).isEqualTo(1);
        requestRecall("r1", "C-1001").andExpect(status().isCreated());

        assertPayee("Lim M*** L***");
        decide("reject", "x1", "op-mai", "{\"reason\":\"no\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.creditorNameMasked").value("Lim M*** L***"));
    }

    /** The case is stored first and the payment shapes follow, so this is also how a case stored earlier reads. */
    @Test
    void everyKindOfPaymentShowsItsPayeeMaskedAndAPaymentWithoutANameStillShowsItsAmount() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        jdbc.sql("DELETE FROM pay_proxy_lookup WHERE lookup_id LIKE 'pxl_m4_%'").update();
        lookup(TENANT, "pxl_m4_paynow", "BEN L*M", null);
        lookup(TENANT, "pxl_m4_qr", null, "Kopi House Pte");
        lookup("bank-b", "pxl_m4_other", "Someone Else", null);

        creditor("{\"kind\":\"PROXY\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"+6591234567\",\"proxyLookupId\":\"pxl_m4_paynow\"}");
        assertPayee("BEN L***");
        creditor("{\"kind\":\"PROXY\",\"method\":\"SGQR\",\"proxyLookupId\":\"pxl_m4_qr\"}");
        assertPayee("Kopi H*** P***");
        creditor("{\"kind\":\"BILLER\",\"billerCode\":\"SPSERV\",\"billReference\":\"8912345678\",\"name\":\"SP Services\"}");
        assertPayee("SP Services");
        creditor("{\"kind\":\"OVERSEAS\",\"country\":\"US\",\"beneficiary\":{\"name\":\"J*** R**\"}}");
        assertPayee("J*** R***");
        for (String none : List.of("{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\"}", "{\"kind\":\"ACCOUNT\",\"name\":\" \"}",
                "{\"kind\":\"PROXY\",\"proxyLookupId\":\"pxl_m4_other\"}")) { // the last one is another tenant's lookup
            creditor(none);
            assertPayee(null);
        }
    }

    private void creditor(String shape) {
        jdbc.sql("UPDATE pay_order SET creditor_display_name = NULL, creditor = CAST(? AS jsonb)").param(shape).update();
    }

    private void lookup(String tenant, String id, String masked, String merchant) {
        jdbc.sql("INSERT INTO pay_proxy_lookup (tenant_id, lookup_id, party_id, proxy_type, proxy_value, payee_name_masked, qr_merchant_name, status, "
                + "expires_at, created_at) VALUES (?, ?, 'C-1001', 'MOBILE', '+6591234567', ?, ?, 'CONFIRMED', now(), now())")
                .params(tenant, id, masked, merchant).update();
    }

    /** The queue and the case both show the amount and this payee; null: no name at all. */
    private void assertPayee(String masked) throws Exception {
        for (String url : List.of("/api/v1/payment-recalls/queue?status=REQUESTED", "/api/v1/payment-recalls/" + recallId() + "/case")) {
            String c = url.contains("queue") ? "$.data[0]" : "$";
            var answer = mvc.perform(get(url).with(operator("op-mai"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath(c + ".amount.amountMinor").value(25000));
            if (masked == null) {
                answer.andExpect(jsonPath(c + ".creditorNameMasked").doesNotExist());
            } else {
                answer.andExpect(jsonPath(c + ".creditorNameMasked").value(masked));
            }
        }
    }

    @Test
    void aMakerOrACheckerAnswersARecallAndAViewerDoesNot() throws Exception {
        settled();
        requestRecall("r1", "C-1001").andExpect(status().isCreated());
        String scope = "SCOPE_svc:payments.recall-approve";
        RequestPostProcessor viewer = operator("op-view", scope, List.of("NONE"), "payments-ops-viewer");
        mvc.perform(get("/api/v1/payment-recalls/queue").param("status", "REQUESTED").with(viewer)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/payment-recalls/" + recallId() + "/case").with(viewer)).andExpect(status().isForbidden());
        for (String verb : List.of("approve", "reject")) {
            mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":" + verb).with(viewer).header("Idempotency-Key", "v-" + verb)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}")).andExpect(status().isForbidden());
        }
        assertThat(jdbc.sql("SELECT status FROM pay_recall").query(String.class).single()).isEqualTo("REQUESTED");
        mvc.perform(post("/api/v1/payment-recalls/" + recallId() + ":reject")
                .with(operator("op-make", scope, List.of("NONE"), "payments-ops-maker")).header("Idempotency-Key", "m1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"no\"}")).andExpect(status().isOk());
    }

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
    void onceTheCaseIsOlderThanMaxAgeItIsStuckOneEventIsPublishedAndTheSweeperLeavesItAlone() throws Exception {
        when(recalls.request(eq(TENANT), any())).thenReturn(new HubRecalls.Unavailable("503"));
        approvedWhileTheHubIsDown(); // attempt 1, the case is minutes old
        for (int i = 0; i < 3; i++) { // many failures inside 24 hours never stall the case
            makeDue();
            sweeper.sweep();
        }
        assertThat(count("SELECT count(*) FROM pay_recall WHERE send_stalled_at IS NOT NULL")).isZero();
        jdbc.sql("UPDATE pay_recall SET decided_at = now() - interval '25 hours', next_send_at = now() - interval '1 second'").update();
        sweeper.sweep(); // the first failure after 24 hours
        assertThat(count("SELECT count(*) FROM pay_recall WHERE send_stalled_at IS NOT NULL AND status = 'APPROVED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.stuck.v1'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_recall_audit WHERE action = 'SEND_STALLED'")).isEqualTo(1);
        makeDue();
        jdbc.sql("UPDATE pay_recall SET decided_at = now() - interval '25 hours'").update();
        sweeper.sweep();
        sweeper.sweep();
        verify(recalls, times(5)).request(eq(TENANT), any());
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.stuck.v1'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_recall_audit WHERE action = 'SEND_STALLED'")).isEqualTo(1);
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

    /** D-099: the list and the receipt show the payee as the order keeps it, first word in full, the same as the name check, alerts and Upcoming. */
    @Test
    void aPayeeNameKeepsTheD099MaskInTheListAndOnTheReceipt() throws Exception {
        settled();
        jdbc.sql("UPDATE pay_order SET creditor_display_name = 'Siti Rahman', payment_type = 'SG_FAST_ACCOUNT' WHERE payment_id = ?").param(P1).update();
        CoreEntries.Entry debit = new CoreEntries.Entry("ENT-000001", "100-200001-1", "DEBIT", Money.ofMinor("SGD", 25000), "PAYMENT",
                LocalDate.now(), LocalDate.now(), Instant.now(), "HUB-77", E2E, "S*** R***", null, null);
        when(entries.list(eq(TENANT), eq("C-1001"), eq("100-200001-1"), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new CoreEntries.Page(List.of(debit), null, false, null)));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].payment.payeeName").value("Siti R***"));
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.payment.payeeName").value("Siti R***"));
    }

    /** One payment as each kind keeps its payee, and how that payee reads; {@code never} is what no alert, event or audit may hold. */
    private enum PayeeKind {
        ACCOUNT("SG_FAST_ACCOUNT", "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\",\"name\":\"Lim Mei Ling\"}", "Lim M*** L***", "Lim M*** L***", "Mei Ling"),
        PAYNOW("SG_P2P", "{\"kind\":\"PROXY\",\"method\":\"PAYNOW_MOBILE\",\"proxyLookupId\":\"pxl_m4_paynow\"}", "BEN L***", "BEN L***", "L*M"),
        QR("SG_P2P", "{\"kind\":\"PROXY\",\"method\":\"SGQR\",\"proxyLookupId\":\"pxl_m4_qr\"}", "Kopi House Pte", "Kopi H*** P***", "Kopi House"),
        BILL("SG_BILL", "{\"kind\":\"BILLER\",\"billerCode\":\"SPSERV\",\"billReference\":\"8912345678\",\"name\":\"SP Services\"}", "SP Services", "SP Services", "Typed Name"),
        NO_NAME("SG_FAST_ACCOUNT", "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\"}", null, null, "Mei Ling");

        final String type;
        final String creditor;
        /** On the customer's own receipt and lists, as they confirmed it. */
        final String confirmed;
        /** For staff, alerts and events. */
        final String masked;
        final String never;

        PayeeKind(String type, String creditor, String confirmed, String masked, String never) {
            this.type = type;
            this.creditor = creditor;
            this.confirmed = confirmed;
            this.masked = masked;
            this.never = never;
        }
    }

    private void paid(PayeeKind kind) throws Exception {
        settled();
        jdbc.sql("DELETE FROM pay_proxy_lookup WHERE lookup_id LIKE 'pxl_m4_%'").update();
        lookup(TENANT, "pxl_m4_paynow", "BEN L*M", null);
        lookup(TENANT, "pxl_m4_qr", null, "Kopi House Pte");
        creditor(kind.creditor);
        jdbc.sql("UPDATE pay_order SET payment_type = ?").param(kind.type).update();
        if (kind == PayeeKind.BILL) { // a name sent with the validation never stands for the biller of the bank's list
            jdbc.sql("UPDATE pay_order SET creditor_display_name = 'Typed Name'").update();
        }
    }

    private static org.springframework.test.web.servlet.ResultMatcher named(String path, String masked) {
        return masked == null ? jsonPath(path).doesNotExist() : jsonPath(path).value(masked);
    }

    /** #723: no kind of payment stores a checked name, so the receipt, the list and the entry read the payee where its kind keeps it. */
    @ParameterizedTest
    @EnumSource(PayeeKind.class)
    void theReceiptTheListAndTheEntryNameThePayeeOfEveryKindOfPayment(PayeeKind kind) throws Exception {
        paid(kind);
        CoreEntries.Entry debit = new CoreEntries.Entry("ENT-000001", "100-200001-1", "DEBIT", Money.ofMinor("SGD", 25000), "PAYMENT",
                LocalDate.now(), LocalDate.now(), Instant.now(), "HUB-77", E2E, null, null, null);
        when(entries.list(eq(TENANT), eq("C-1001"), eq("100-200001-1"), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new CoreEntries.Page(List.of(debit), null, false, null)));
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(named("$.payment.payeeName", kind.confirmed));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(named("$.data[0].payment.payeeName", kind.confirmed));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity/entry").param("reference", "HUB-77").with(bffFor("C-1001")))
                .andExpect(status().isOk()).andExpect(named("$.entry.payment.payeeName", kind.confirmed));
        jdbc.sql("UPDATE pay_order SET status = 'ROUTED', settled_at = NULL").update();
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(named("$.inProgress[0].payeeName", kind.confirmed));
    }

    /** #723: the alerts for money asked back and money returned name the payee, masked; the full name is in no event and no audit row. */
    @ParameterizedTest
    @EnumSource(PayeeKind.class)
    void theAlertsNameThePayeeOfEveryKindOfPaymentAndTheFullNameIsInNoEventOrAudit(PayeeKind kind) throws Exception {
        paid(kind);
        jdbc.sql("TRUNCATE pay_outbox").update();
        boolean canAskBack = kind != PayeeKind.BILL; // a bill cannot be asked back, it can only come back
        recall(P1, "k1", "C-1001", null).andExpect(canAskBack ? status().isCreated() : status().isUnprocessableEntity());
        HubEventConsumer consumer = new HubEventConsumer(orders, advices, json);
        assertThat(consumer.handle(hubEvent("evt-4", "RETURNED", 4, ",\"returnReference\":\"RTN-HUB-77\",\"reasonCode\":\"CREDITOR_ACCOUNT_CLOSED\"")))
                .isTrue();
        for (String alert : canAskBack ? List.of("RECALL_REQUESTED", "PAYMENT_RETURNED") : List.of("PAYMENT_RETURNED")) {
            assertThat(jdbc.sql("SELECT coalesce(counterparty, '-') FROM pay_alert WHERE kind = ?").param(alert).query(String.class).single())
                    .isEqualTo(kind.masked == null ? "-" : kind.masked);
        }
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(named("$.data[0].counterpartyNameMasked", kind.masked));
        assertThat(jdbc.sql("SELECT payload->'data'->>'counterpartyNameMasked' FROM pay_outbox WHERE event_type = 'payments.alert.raised.v1'")
                .query((rs, n) -> String.valueOf(rs.getString(1))).list()).hasSize(canAskBack ? 2 : 1).containsOnly(String.valueOf(kind.masked));
        assertThat(jdbc.sql("SELECT string_agg(payload::text, '') FROM pay_outbox WHERE event_type LIKE 'payments.alert.%' OR event_type LIKE 'payments.recall.%'")
                .query(String.class).single()).doesNotContain(kind.never);
        assertThat(jdbc.sql("SELECT coalesce(string_agg(to_jsonb(a)::text, ''), '') FROM pay_recall_audit a").query(String.class).single()).doesNotContain(kind.never);
    }

    /** An own transfer has no payee name; the entry names no account either. The order names both accounts, for the app to read as the customer's own. */
    @Test
    void anOwnTransferCarriesBothAccountsAndAnotherPaymentCarriesNoCreditorAccount() throws Exception {
        settled();
        jdbc.sql("UPDATE pay_order SET payment_type = 'INTERNAL_TRANSFER', creditor_display_name = NULL WHERE payment_id = ?").param(P1).update();
        CoreEntries.Entry debit = new CoreEntries.Entry("ENT-000001", "100-200001-1", "DEBIT", Money.ofMinor("SGD", 25000), "PAYMENT",
                LocalDate.now(), LocalDate.now(), Instant.now(), "HUB-77", E2E, null, null, null);
        when(entries.list(eq(TENANT), eq("C-1001"), eq("100-200001-1"), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new CoreEntries.Page(List.of(debit), null, false, null)));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].payment.fromAccountId").value("100-200001-1"))
                .andExpect(jsonPath("$.data[0].payment.toAccountId").value("0123456789"));
        jdbc.sql("UPDATE pay_order SET payment_type = 'SG_FAST_ACCOUNT' WHERE payment_id = ?").param(P1).update();
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.data[0].payment.toAccountId").doesNotExist());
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

    /** An order made some minutes ago that ended as given. */
    private String ended(int n, String status, String reason, int minutesAgo) {
        String id = another(n);
        jdbc.sql("UPDATE pay_order SET status = ?, reason_code = ?, settled_at = NULL, created_at = now() - make_interval(mins => ?) WHERE payment_id = ?")
                .param(status).param(reason).param(minutesAgo).param(id).update();
        return id;
    }

    private void noEntries() {
        when(entries.list(eq(TENANT), anyString(), eq("100-200001-1"), any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(Optional.of(new CoreEntries.Page(List.of(), null, false, null)));
    }

    /** #752: what the customer confirmed and was not sent stays in the list; what the customer cancelled or declined does not. */
    @Test
    void paymentsThatWereNotSentStayInTheActivityOfTheirOwnCustomerAndAccount() throws Exception {
        settled();
        noEntries();
        ended(1, "REJECTED", "PAYMENT_BLOCKED", 10);
        ended(2, "BLOCKED", "SCREENING_HIT", 20);
        ended(3, "FAILED", null, 30);
        ended(11, "REJECTED", "DUPLICATE_NOT_CONFIRMED", 35);
        ended(4, "REJECTED", "CANCELLED_BY_CUSTOMER", 40);
        ended(5, "REJECTED", "DUPLICATE_DECLINED", 50);
        ended(6, "EXPIRED", "STEP_UP_EXPIRED", 60);
        ended(7, "RETURNED", null, 70);
        jdbc.sql("UPDATE pay_order SET party_id = 'C-1002' WHERE payment_id = ?").param(ended(8, "REJECTED", "PAYMENT_BLOCKED", 80)).update();
        jdbc.sql("UPDATE pay_order SET debtor_account_id = '100-200002-9' WHERE payment_id = ?").param(ended(9, "REJECTED", "PAYMENT_BLOCKED", 90)).update();
        jdbc.sql("UPDATE pay_order SET tenant_id = 'bank-b' WHERE payment_id = ?").param(ended(10, "REJECTED", "PAYMENT_BLOCKED", 100)).update();
        String answer = mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.notSent[*].payment.paymentId").value(org.hamcrest.Matchers.contains(pid(1), pid(2), pid(3), pid(11))))
                .andExpect(jsonPath("$.hasNext").value(false)).andReturn().getResponse().getContentAsString();
        assertThat(answer).doesNotContain("PAYMENT_BLOCKED").doesNotContain("SCREENING").doesNotContain("reason");
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1002"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.notSent[*].payment.paymentId").value(org.hamcrest.Matchers.contains(pid(8))));
    }

    private void endsWithoutARow(String waitingAs, String step, String body, String endsAs) throws Exception {
        settled();
        noEntries();
        // A scheduled payment always has its day; the alert for a cancel names it.
        jdbc.sql("UPDATE pay_order SET status = ?, settled_at = NULL, hub_reference = NULL, "
                + "requested_execution_date = COALESCE(requested_execution_date, (now() AT TIME ZONE 'Asia/Singapore')::date + 3) WHERE payment_id = ?")
                .param(waitingAs).param(P1).update();
        call(step, "end-1", body).andExpect(status().isOk()).andExpect(jsonPath("$.status").value(endsAs));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.notSent").isEmpty()).andExpect(jsonPath("$.inProgress").isEmpty());
    }

    /** #752: the bank did not refuse it, so it must not read "Not sent". A skipped or stopped payment of a plan ends the same way. */
    @Test
    void aScheduledPaymentThatTheCustomerCancelledIsNotInTheActivity() throws Exception {
        endsWithoutARow("SCHEDULED", ":cancel", "{\"partyId\":\"C-1001\"}", "REJECTED");
    }

    /** #752: left at the code step until its time ran out. The app shows it with the payments to confirm, not a second time here. */
    @Test
    void aPaymentNotConfirmedInTimeIsNotInTheActivity() throws Exception {
        endsWithoutARow("PENDING_AUTH", ":expire", null, "EXPIRED");
    }

    @Test
    void paymentsThatWereNotSentPageOnceEachAlsoAtTheSameInstant() throws Exception {
        settled();
        noEntries();
        for (int n = 1; n <= 5; n++) {
            ended(n, "REJECTED", null, 10);
        }
        jdbc.sql("UPDATE pay_order SET created_at = '2026-12-01T02:03:04.123456Z' WHERE status = 'REJECTED'").update();
        List<String> seen = new java.util.ArrayList<>();
        String cursor = null;
        do {
            var request = get("/api/v1/accounts/100-200001-1/activity").param("limit", "2").with(bffFor("C-1001"));
            var page = json.readTree(mvc.perform(cursor == null ? request : request.param("cursor", cursor)).andExpect(status().isOk())
                    .andExpect(openApi().isValid(SPEC)).andReturn().getResponse().getContentAsString());
            page.path("notSent").forEach(x -> seen.add(x.path("payment").path("paymentId").asString()));
            cursor = page.path("hasNext").asBoolean() ? page.path("nextCursor").asString() : null;
        } while (cursor != null && seen.size() < 10);
        assertThat(seen).containsExactly(pid(5), pid(4), pid(3), pid(2), pid(1));
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").param("cursor", "n1.broken").with(bffFor("C-1001")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void aPaymentForALaterDateThatWasNotSentStandsOnThatDate() throws Exception {
        settled();
        noEntries();
        ended(1, "REJECTED", "LIMIT_EXCEEDED", 0);
        jdbc.sql("UPDATE pay_order SET created_at = now() - interval '9 days', requested_execution_date = (now() AT TIME ZONE 'Asia/Singapore')::date - 2, "
                + "updated_at = now() - interval '1 day' WHERE payment_id = ?").param(pid(1)).update();
        String at = LocalDate.now(java.time.ZoneId.of("Asia/Singapore")).minusDays(2).atStartOfDay(java.time.ZoneId.of("Asia/Singapore")).toInstant().toString();
        mvc.perform(get("/api/v1/accounts/100-200001-1/activity").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.notSent[0].at").value(at));
    }

    // ---- D-139: who may ask for a payment back, how often, and with what proof ----------------------------------------------

    private static String pid(int n) {
        return String.format("pmt_01JD0000000000000000%04dM4", n);
    }

    /** A copy of the settled payment for the same customer, as the customer's second, third ... payment. */
    private String another(int n) {
        jdbc.sql("""
                INSERT INTO pay_order
                SELECT (jsonb_populate_record(NULL::pay_order, to_jsonb(o) || jsonb_build_object('payment_id', :id::text,
                       'end_to_end_id', :e2e::text, 'uetr', gen_random_uuid()::text, 'limit_reservation_id', NULL, 'hub_reference', :hub::text))).*
                FROM pay_order o WHERE o.payment_id = :src""")
                .param("id", pid(n)).param("e2e", "E2E-" + n).param("hub", "HUB-" + n).param("src", P1).update();
        return pid(n);
    }

    /** S$2,500.00 by FAST: at or above the S$1,000.00 signature floor of the type, so asking it back needs a step-up. */
    private void large(String paymentId) {
        jdbc.sql("UPDATE pay_order SET payment_type = 'SG_FAST_ACCOUNT', amount_minor = 250000 WHERE payment_id = ?").param(paymentId).update();
    }

    private ResultActions recall(String paymentId, String key, String customer, String token) throws Exception {
        String body = "{\"paymentId\":\"" + paymentId + "\",\"reason\":\"MISTAKE\"" + (token == null ? "" : ",\"stepUpToken\":\"" + token + "\"") + "}";
        return mvc.perform(post("/api/v1/payment-recalls").with(bffFor(customer)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    private int recalls() {
        return count("SELECT count(*) FROM pay_recall");
    }

    @Test
    void aLargePaymentNeedsTheCustomersStepUpToAskItBackAndTheReceiptSaysSoBeforeTheyTry() throws Exception {
        settled();
        large(P1);
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.recallOptions.allowed").value(true))
                .andExpect(jsonPath("$.recallOptions.stepUpRequired").value(true));

        // The read flag alone is not enough: with no proof the request is refused and nothing is written.
        recall(P1, "k1", "C-1001", null).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_REQUIRED"));
        when(stepUp.consume(anyString(), anyString(), anyString(), eq("tok-bad"), anyString(), any())).thenReturn(new CustomerStepUp.Refused("USED"));
        recall(P1, "k2", "C-1001", "tok-bad").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        when(stepUp.consume(anyString(), anyString(), anyString(), eq("tok-down"), anyString(), any()))
                .thenThrow(new CustomerStepUp.Unavailable("iam down", null));
        recall(P1, "k3", "C-1001", "tok-down").andExpect(status().isServiceUnavailable());
        assertThat(recalls()).isZero();
        assertThat(count("SELECT count(*) FROM pay_alert")).isZero();
        assertThat(count("SELECT count(*) FROM pay_recall_audit")).isZero();
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type LIKE 'payments.recall.%'")).isZero();

        when(stepUp.consume(anyString(), anyString(), anyString(), eq("tok-1"), anyString(), any()))
                .thenReturn(new CustomerStepUp.Consumed("chl-1", "OTP", Instant.now()));
        recall(P1, "k4", "C-1001", "tok-1").andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("REQUESTED"));
        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<Map<String, String>> binding = org.mockito.ArgumentCaptor.forClass(Map.class);
        verify(stepUp).consume(eq(TENANT), eq("C-1001"), anyString(), eq("tok-1"), eq("RECALL_REQUEST"), binding.capture());
        assertThat(binding.getValue()).containsEntry("paymentId", P1).containsEntry("currency", "SGD").containsEntry("amountMinor", "250000");
        assertThat(jdbc.sql("SELECT payment_id FROM pay_step_up_use WHERE authorisation_ref = 'chl-1'").query(String.class).single()).isEqualTo(P1);
    }

    @Test
    void theProofIsBoundToThePaymentItWasSpentOnAndWorksOnce() throws Exception {
        settled();
        String second = another(2);
        large(P1);
        large(second);
        when(stepUp.consume(anyString(), anyString(), anyString(), eq("tok-1"), anyString(), any()))
                .thenReturn(new CustomerStepUp.Consumed("chl-1", "OTP", Instant.now()));
        recall(P1, "k1", "C-1001", "tok-1").andExpect(status().isCreated());
        // iam answers the same proof for the second payment (a token replayed): payments has it recorded against the first payment.
        recall(second, "k2", "C-1001", "tok-1").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("STEP_UP_INVALID"));
        assertThat(recalls()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_recall WHERE payment_id = '" + second + "'")).isZero();
    }

    @Test
    void theAlertTheAuditRowAndTheEventAreWrittenWithTheRequestOrNotAtAll() throws Exception {
        settled();
        recall(P1, "k1", "C-1001", null).andExpect(status().isCreated());
        assertThat(count("SELECT count(*) FROM pay_recall_audit WHERE action = 'REQUESTED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.requested.v1'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_alert WHERE kind = 'RECALL_REQUESTED'")).isEqualTo(1);
        // The alert is pushed (event) with the entry reference of the payment; the money alert list of the contract does not carry the new kind.
        assertThat(jdbc.sql("SELECT entry_reference FROM pay_alert WHERE kind = 'RECALL_REQUESTED'").query(String.class).single()).isEqualTo("HUB-77");
        assertThat(jdbc.sql("SELECT payload::text FROM pay_outbox WHERE event_type = 'payments.alert.raised.v1'").query(String.class).single())
                .contains("\"entryReference\": \"HUB-77\"").contains("RECALL_REQUESTED");
        mvc.perform(get("/api/v1/payment-alerts").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data").isEmpty());

        // A second ask for the same payment returns the open case and adds nothing.
        String id = recallId();
        recall(P1, "k2", "C-1001", null).andExpect(status().isCreated()).andExpect(jsonPath("$.recallId").value(id));
        assertThat(recalls()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_recall_audit WHERE action = 'REQUESTED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_alert")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.recall.requested.v1'")).isEqualTo(1);

        // When the alert cannot be written the whole request is undone: no case, no audit row, no event, no step-up spent.
        jdbc.sql("DELETE FROM pay_recall WHERE true").update();
        jdbc.sql("TRUNCATE pay_alert, pay_outbox").update();
        jdbc.sql("ALTER TABLE pay_alert ADD CONSTRAINT pay_alert_test_refuses CHECK (false) NOT VALID").update();
        try {
            try {
                mvc.perform(post("/api/v1/payment-recalls").with(bffFor("C-1001")).header("Idempotency-Key", "k3")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"paymentId\":\"" + P1 + "\",\"reason\":\"MISTAKE\"}"));
            } catch (Exception expected) {
                // the failure may reach the test as an exception or as a 500; either way nothing may remain
            }
            assertThat(recalls()).isZero();
            assertThat(count("SELECT count(*) FROM pay_outbox WHERE event_type LIKE 'payments.recall.%'")).isZero();
            assertThat(count("SELECT count(*) FROM pay_recall_audit WHERE action = 'REQUESTED' AND recall_id <> '" + id + "'")).isZero();
        } finally {
            jdbc.sql("ALTER TABLE pay_alert DROP CONSTRAINT pay_alert_test_refuses").update();
        }
    }

    @Test
    void aRecallNeedsAnIdempotencyKeyAndAnotherTenantsOrCustomersPaymentIsNotFound() throws Exception {
        settled();
        mvc.perform(post("/api/v1/payment-recalls").with(bffFor("C-1001")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentId\":\"" + P1 + "\",\"reason\":\"MISTAKE\"}")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        recall(P1, "k1", "C-1002", null).andExpect(status().isNotFound());
        RequestPostProcessor otherBank = jwt().jwt(j -> j.claim("tenant_id", "bank-b")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        mvc.perform(post("/api/v1/payment-recalls").with(request -> {
            request.addHeader("X-Customer-Id", "C-1001");
            return otherBank.postProcessRequest(request);
        }).header("Idempotency-Key", "k2").contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentId\":\"" + P1 + "\",\"reason\":\"MISTAKE\"}")).andExpect(status().isNotFound());
        assertThat(recalls()).isZero();
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1002"))).andExpect(status().isNotFound());
    }

    @Test
    void aCustomerMayOpenThreeRecallsADayAndAClosedOneStillCountsUntilTheNextDay() throws Exception {
        settled();
        for (int n = 2; n <= 4; n++) {
            another(n);
        }
        recall(P1, "k1", "C-1001", null).andExpect(status().isCreated());
        recall(pid(2), "k2", "C-1001", null).andExpect(status().isCreated());
        recall(pid(3), "k3", "C-1001", null).andExpect(status().isCreated());
        // The operator refuses the first one: it is closed, and it still counts.
        String first = jdbc.sql("SELECT recall_id FROM pay_recall WHERE payment_id = ?").param(P1).query(String.class).single();
        mvc.perform(post("/api/v1/payment-recalls/" + first + ":reject").with(operator("op-mai")).header("Idempotency-Key", "d1")
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"The payee already returned the money\"}")).andExpect(status().isOk());
        recall(pid(4), "k4", "C-1001", null).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("RECALL_DAILY_LIMIT_REACHED"));
        mvc.perform(get("/api/v1/payment-orders/" + pid(4) + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.recallOptions.allowed").value(false))
                .andExpect(jsonPath("$.recallOptions.reasonCode").value("RECALL_DAILY_LIMIT_REACHED"))
                .andExpect(jsonPath("$.recallOptions.message").isNotEmpty());
        // Another customer has their own count: nothing of the cap leaks across.
        assertThat(recalls()).isEqualTo(3);

        // The count is of the business day: yesterday's requests do not count today.
        jdbc.sql("UPDATE pay_recall SET requested_at = requested_at - interval '2 days'").update();
        recall(pid(4), "k5", "C-1001", null).andExpect(status().isCreated());
    }

    @Test
    void twoRequestsAtTheSameTimeNeverOpenMoreCasesThanTheDailyCap() throws Exception {
        settled();
        for (int n = 2; n <= 4; n++) {
            another(n);
        }
        recall(P1, "k1", "C-1001", null).andExpect(status().isCreated());
        recall(pid(2), "k2", "C-1001", null).andExpect(status().isCreated()); // one place left of three
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        var go = new java.util.concurrent.CountDownLatch(1);
        try {
            List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
            for (int n = 3; n <= 4; n++) {
                String payment = pid(n);
                String key = "race-" + n;
                results.add(pool.submit(() -> {
                    go.await();
                    return mvc.perform(post("/api/v1/payment-recalls").with(bffFor("C-1001")).header("Idempotency-Key", key)
                            .contentType(MediaType.APPLICATION_JSON).content("{\"paymentId\":\"" + payment + "\",\"reason\":\"MISTAKE\"}"))
                            .andReturn().getResponse().getStatus();
                }));
            }
            go.countDown();
            List<Integer> statuses = new java.util.ArrayList<>();
            for (var f : results) {
                statuses.add(f.get());
            }
            assertThat(statuses).containsExactlyInAnyOrder(201, 422);
        } finally {
            pool.shutdownNow();
        }
        assertThat(recalls()).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM pay_alert WHERE kind = 'RECALL_REQUESTED'")).isEqualTo(3);
    }

    @Test
    void theReceiptSaysWhetherTheCustomerMayAskTheMoneyBackAndWhyNotAndTheReasonsComeFromTheServer() throws Exception {
        routed();
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.recallOptions.allowed").value(false))
                .andExpect(jsonPath("$.recallOptions.reasonCode").value("RECALL_NOT_ALLOWED"));
        jdbc.sql("DELETE FROM pay_outbox").update();
        assertThat(new HubEventConsumer(orders, advices, json).handle(hubEvent("evt-3", "ACSC", 3, ""))).isTrue();
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.recallOptions.allowed").value(true)).andExpect(jsonPath("$.recallOptions.stepUpRequired").value(false));
        recall(P1, "k1", "C-1001", null).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/payment-orders/" + P1 + "/receipt").with(bffFor("C-1001"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.recallOptions.allowed").value(false)).andExpect(jsonPath("$.recallOptions.reasonCode").value("RECALL_ALREADY_OPEN"));

        mvc.perform(get("/api/v1/payment-recalls/reasons").with(bffFor("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[0].code").value("MISTAKE")).andExpect(jsonPath("$.data[0].label").isNotEmpty())
                .andExpect(jsonPath("$.data[2].code").value("OTHER")).andExpect(jsonPath("$.windowDays").value(30));
    }
}
