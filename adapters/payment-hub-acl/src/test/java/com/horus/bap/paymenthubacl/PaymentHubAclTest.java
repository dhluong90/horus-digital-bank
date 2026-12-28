package com.horus.bap.paymenthubacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.ResultMatcher;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The control cases of payment flow design 7.8 and ADR-0008 against the {@code simulated} hub, a real PostgreSQL and the
 * {@code payment-hub-acl} contract. Each test runs as its own tenant, so the in-memory hubs never share state.
 */
@SpringBootTest(properties = {
        "horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "acl.payment-hub.backend=simulated", "acl.payment-hub.valid-until-grace=1s", "acl.payment-hub.poll-interval=200ms",
        "acl.payment-hub.poll-max-interval=2s", "acl.payment-hub.push-recheck=1h", "acl.payment-hub.poll-batch=3",
        "acl.payment-hub.simulated.control-enabled=true", "acl.payment-hub.simulated.step-delay=100ms",
        "acl.payment-hub.simulated.late-delay=1500ms", "acl.payment-hub.simulated.recall-delay=200ms"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class PaymentHubAclTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_hub");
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

    static final String SPEC = "../../libs/adapter-sdk/api/payment-hub-acl.yaml";
    static final Duration WAIT = Duration.ofSeconds(10);

    /** Every response, 422 HubProblem bodies included, is checked strictly against the contract. */
    static ResultMatcher contract() {
        return openApi().isValid(SPEC);
    }
    static final AtomicInteger SEQ = new AtomicInteger();

    static final String ACK = "payment-hub.payment.acknowledged.v1";
    static final String ACCEPTED = "payment-hub.payment.accepted.v1";
    static final String PENDING = "payment-hub.payment.pending.v1";
    static final String SENT = "payment-hub.payment.sent.v1";
    static final String SETTLED = "payment-hub.payment.settled.v1";
    static final String REJECTED = "payment-hub.payment.rejected.v1";
    static final String RETURNED = "payment-hub.payment.returned.v1";
    static final String RECALL_ANSWERED = "payment-hub.recall.answered.v1";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    String tenant;
    String paymentId;
    String e2e;
    Instant validUntil;

    @BeforeEach
    void freshBank() {
        int n = SEQ.incrementAndGet();
        tenant = "bank-t" + n + "-" + UUID.randomUUID().toString().substring(0, 6);
        paymentId = "pmt_01JD00000000000000000000%02d".formatted(n);
        e2e = "E2E01JD00000000000000000%04d".formatted(n);
        validUntil = Instant.now().plusSeconds(30).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** One column of this test's submission. */
    String column(String name) {
        return jdbc.sql("SELECT " + name + "::text FROM pha_submission WHERE tenant_id = ? AND payment_id = ?").params(tenant, paymentId)
                .query(String.class).optional().orElse(null);
    }

    static RequestPostProcessor payments(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.read"));
    }

    static RequestPostProcessor operator(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.simulate"));
    }

    /** SGD 125.00 from Satish's account to Tan Mei Ling's PayNow proxy, the rule-card example. */
    static String instruction(String paymentId, String e2e, Instant validUntil, long minor) {
        return """
                {"paymentId":"%s","endToEndId":"%s","uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","serviceLevel":"INSTANT",
                 "amount":{"currency":"SGD","amountMinor":%d},"validUntil":"%s",
                 "debtor":{"accountId":"100-200001-1","name":"Satish Kumar"},
                 "creditor":{"kind":"ACCOUNT","accountId":"200-100777-3","bankCode":"DBSSSGSG","name":"Tan Mei Ling"},
                 "remittanceInformation":"Dinner","holdReference":"HLD-0001"}"""
                .formatted(paymentId, e2e, minor, validUntil);
    }

    ResultActions submit(String key, Instant validUntil, long minor) throws Exception {
        return mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(instruction(paymentId, e2e, validUntil, minor)))
                .andExpect(contract());
    }

    ResultActions submit() throws Exception {
        return submit(paymentId, validUntil, 12500);
    }

    void script(String json) throws Exception {
        mvc.perform(post("/hub/v1/simulator/scripts").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isNoContent());
    }

    void mode(String json) throws Exception {
        mvc.perform(put("/hub/v1/simulator/mode").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk());
    }

    ResultActions query() throws Exception {
        return mvc.perform(get("/hub/v1/payment-orders/" + e2e).with(payments(tenant))).andExpect(status().isOk())
                .andExpect(contract());
    }

    List<String> events() {
        return jdbc.sql("SELECT event_type FROM pha_outbox WHERE tenant_id = ? ORDER BY created_at, id").param(tenant)
                .query(String.class).list();
    }

    int count(String sql) {
        return jdbc.sql(sql).param(tenant).query(Integer.class).single();
    }

    void awaitEvents(String... types) {
        await().atMost(WAIT).untilAsserted(() -> assertThat(events()).containsExactly(types));
    }

    // ---- control cases ------------------------------------------------------------------------------------------

    @Test
    void anUnscriptedOrderSettlesWithOneEventPerHubStatus() throws Exception {
        submit().andExpect(status().isAccepted()).andExpect(jsonPath("$.ackStatus").value("ACTC"))
                .andExpect(jsonPath("$.hubReference").exists())
                .andExpect(header().string("Location", "/hub/v1/payment-orders/" + e2e))
                .andExpect(header().string("Idempotency-Replayed", "false"));
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        query().andExpect(jsonPath("$.hubStatus").value("ACSC")).andExpect(jsonPath("$.final").value(true));
        assertThat(jdbc.sql("SELECT payload->>'source' FROM pha_outbox WHERE tenant_id = ? LIMIT 1").param(tenant)
                .query(String.class).single()).isEqualTo("/horus/dbk/payment-hub-acl");
    }

    /** Rohan Nair's account answers a name check with BE01; the customer sees NAME_MISMATCH, not UNMAPPED (#442). */
    @Test
    void aNameCheckRefusalBe01MapsToNameMismatch() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"REJECT_AT_SUBMIT\",\"isoReasonCode\":\"BE01\"}".formatted(e2e));
        submit().andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.isoReasonCode").value("BE01")).andExpect(jsonPath("$.reasonCode").value("NAME_MISMATCH"));
    }

    @Test
    void aRejectAtSubmissionIsAFinal422WithTheIsoCodeAndNoEvent() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"REJECT_AT_SUBMIT\",\"isoReasonCode\":\"AM04\"}".formatted(e2e));
        submit().andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("HUB_REJECTED"))
                .andExpect(jsonPath("$.isoReasonCode").value("AM04")).andExpect(jsonPath("$.reasonCode").value("INSUFFICIENT_FUNDS"));
        submit().andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.isoReasonCode").value("AM04"));
        assertThat(events()).isEmpty();
    }

    @Test
    void aRejectAfterAcceptanceArrivesAsARejectedEventWithItsIsoCode() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"REJECT_AFTER_ACCEPT\",\"isoReasonCode\":\"AC04\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, REJECTED);
        assertThat(jdbc.sql("SELECT payload->'data'->>'reasonCode' FROM pha_outbox WHERE tenant_id = ? AND event_type = ?")
                .param(tenant).param(REJECTED).query(String.class).single()).isEqualTo("CREDITOR_ACCOUNT_CLOSED");
        query().andExpect(jsonPath("$.hubStatus").value("RJCT")).andExpect(jsonPath("$.final").value(true));
    }

    @Test
    void aLateFinalStatusStillArrivesAfterTheChannelHasStoppedWaiting() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"LATE_STATUS\",\"delaySeconds\":2}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT);
        query().andExpect(jsonPath("$.final").value(false));
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
    }

    @Test
    void aLostStatusIsRecoveredByTheStatusQuery() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"LOST_STATUS\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT);
        await().atMost(WAIT).untilAsserted(() -> query().andExpect(jsonPath("$.hubStatus").value("ACSC"))
                .andExpect(jsonPath("$.final").value(true)));
        assertThat(events()).doesNotContain(SETTLED);
    }

    @Test
    void aDuplicatePushBecomesOneEvent() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"DUPLICATE_STATUS\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        Thread.sleep(300); // the second copies are delivered right after the first
        assertThat(events()).containsExactly(ACK, ACCEPTED, SENT, SETTLED);
        assertThat(count("SELECT count(*) FROM pha_inbox WHERE tenant_id = ?")).isEqualTo(4);
    }

    @Test
    void outOfOrderStatusesAreRelayedAsTheyComeAndTheQueryShowsTheStatusOfRecord() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"OUT_OF_ORDER\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SETTLED, SENT);
        query().andExpect(jsonPath("$.hubStatus").value("ACSC")).andExpect(jsonPath("$.final").value(true));
        // The late ACSP is relayed but never moves the recorded status back from ACSC, so the poller never reopens it.
        assertThat(column("last_status")).isEqualTo("ACSC");
        assertThat(column("next_poll_at")).isNull();
    }

    @Test
    void aSubmitThatTimesOutButWasReceivedIsReconciledByQueryNeverResent() throws Exception {
        // The hub holds the order at ACTC for a second, so the reconciliation's query is what learns ACTC.
        script("{\"endToEndId\":\"%s\",\"scenario\":\"TIMEOUT_RECEIVED\",\"delaySeconds\":1}".formatted(e2e));
        submit().andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("HUB_TIMEOUT"));
        submit().andExpect(status().isAccepted()).andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.hubReference").exists()).andExpect(jsonPath("$.holdConsumedByHub").value(true));
        // The status the query found is an event like any other (review of #273, S3).
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        assertThat(count("SELECT count(*) FROM pha_inbox WHERE tenant_id = ? AND hub_message_id LIKE 'query:%'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pha_message_log WHERE tenant_id = ? AND kind = 'SUBMIT'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM pha_message_log WHERE tenant_id = ? AND kind = 'RECONCILED'")).isEqualTo(1);
    }

    @Test
    void notFoundBecomesFinalOnlyAfterValidUntilPlusGraceWhenTheHubHonoursIt() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"NOT_RECEIVED\"}".formatted(e2e));
        validUntil = Instant.now().plusSeconds(1);
        submit(paymentId, validUntil, 12500).andExpect(status().isGatewayTimeout());
        query().andExpect(jsonPath("$.hubStatus").value("NOT_FOUND")).andExpect(jsonPath("$.submissionSeen").value(true))
                .andExpect(jsonPath("$.final").value(false));
        Thread.sleep(Duration.between(Instant.now(), validUntil.plusSeconds(1).plusMillis(200)).toMillis());
        query().andExpect(jsonPath("$.final").value(true)).andExpect(jsonPath("$.reasonCode").value("NOT_RECEIVED_BY_HUB"));
        submit(paymentId, validUntil, 12500).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALID_UNTIL_PASSED"))
                .andExpect(jsonPath("$.reasonCode").value("NOT_RECEIVED_BY_HUB"));
        assertThat(events()).isEmpty();
        // Final "not received" is a terminal state: the order leaves the poller's queue.
        assertThat(column("state")).isEqualTo("NOT_RECEIVED");
        assertThat(column("next_poll_at")).isNull();
        query().andExpect(jsonPath("$.final").value(true));
    }

    @Test
    void thePollerClosesAnUnconfirmedOrderAsNotReceivedOnceFinal() throws Exception {
        mode("{\"statusPush\":false}");
        script("{\"endToEndId\":\"%s\",\"scenario\":\"NOT_RECEIVED\"}".formatted(e2e));
        validUntil = Instant.now().plusSeconds(1);
        submit(paymentId, validUntil, 12500).andExpect(status().isGatewayTimeout());
        assertThat(column("state")).isEqualTo("UNCONFIRMED");
        await().atMost(WAIT).untilAsserted(() -> assertThat(column("state")).isEqualTo("NOT_RECEIVED"));
        assertThat(column("next_poll_at")).isNull();
        assertThat(events()).isEmpty();
    }

    @Test
    void notFoundIsNeverFinalWhenTheHubDoesNotHonourValidUntilBecauseTheOrderCanStillLand() throws Exception {
        mode("{\"honoursValidUntil\":false}");
        script("{\"endToEndId\":\"%s\",\"scenario\":\"LANDS_LATE\",\"delaySeconds\":3}".formatted(e2e));
        validUntil = Instant.now().plusSeconds(1);
        submit(paymentId, validUntil, 12500).andExpect(status().isGatewayTimeout());
        Thread.sleep(Duration.between(Instant.now(), validUntil.plusSeconds(1).plusMillis(200)).toMillis());
        query().andExpect(jsonPath("$.hubStatus").value("NOT_FOUND")).andExpect(jsonPath("$.final").value(false));
        awaitEvents(ACCEPTED, SENT, SETTLED); // it landed after validUntil and settled
    }

    @Test
    void aLateLandingIsDroppedByAHubThatHonoursValidUntil() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"LANDS_LATE\",\"delaySeconds\":2}".formatted(e2e));
        validUntil = Instant.now().plusSeconds(1);
        submit(paymentId, validUntil, 12500).andExpect(status().isGatewayTimeout());
        Thread.sleep(Duration.between(Instant.now(), validUntil.plusSeconds(1).plusMillis(1200)).toMillis());
        query().andExpect(jsonPath("$.hubStatus").value("NOT_FOUND")).andExpect(jsonPath("$.final").value(true));
        assertThat(events()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"ACK", "EVENT", "QUERY"})
    void pendingDuringEndOfDayIsFollowedByEveryLaterStatus(String pendingAs) throws Exception {
        mvc.perform(post("/hub/v1/simulator/windows").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"state\":\"STAND_IN\",\"serviceLevels\":[\"INSTANT\"],\"durationSeconds\":600,\"pendingAs\":\"%s\"}"
                                .formatted(pendingAs)))
                .andExpect(status().isNoContent());
        mvc.perform(get("/hub/v1/availability?serviceLevel=INSTANT").with(payments(tenant))).andExpect(status().isOk())
                .andExpect(contract()).andExpect(jsonPath("$.serviceLevels[0].state").value("STAND_IN"));
        submit().andExpect(status().isAccepted()).andExpect(jsonPath("$.ackStatus").value("ACK".equals(pendingAs) ? "PDNG" : "ACTC"));
        List<String> pending = switch (pendingAs) {
            case "ACK" -> List.of(PENDING);
            case "EVENT" -> List.of(ACK, PENDING);
            default -> List.of(ACK);
        };
        awaitEvents(pending.toArray(String[]::new));
        // A stuck PDNG stays pending and never final: the order stays ROUTED in payments.
        query().andExpect(jsonPath("$.hubStatus").value("PDNG")).andExpect(jsonPath("$.final").value(false));
        mvc.perform(delete("/hub/v1/simulator/windows").with(operator(tenant))).andExpect(status().isOk())
                .andExpect(jsonPath("$.released").value(1));
        List<String> all = new java.util.ArrayList<>(pending);
        all.addAll(List.of(ACCEPTED, SENT, SETTLED));
        awaitEvents(all.toArray(String[]::new));
    }

    @Test
    void pendingCanEndInAReject() throws Exception {
        mvc.perform(post("/hub/v1/simulator/windows").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"state\":\"QUEUING\",\"durationSeconds\":600,\"pendingAs\":\"ACK\"}")).andExpect(status().isNoContent());
        script("{\"endToEndId\":\"%s\",\"scenario\":\"SETTLE\",\"sequence\":[\"ACCP\",\"RJCT\"],\"isoReasonCode\":\"AC06\"}".formatted(e2e));
        submit().andExpect(status().isAccepted()).andExpect(jsonPath("$.ackStatus").value("PDNG"));
        mvc.perform(delete("/hub/v1/simulator/windows").with(operator(tenant))).andExpect(status().isOk());
        awaitEvents(PENDING, ACCEPTED, REJECTED);
    }

    @Test
    void aClosedHubAnswers503AndTheSameKeyMayBeRetried() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"UNAVAILABLE\"}".formatted(e2e));
        submit().andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("HUB_UNAVAILABLE"));
        submit().andExpect(status().isAccepted()).andExpect(header().string("Idempotency-Replayed", "false"));
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
    }

    @Test
    void aReturnAfterSettlementCarriesTheReturnedAmount() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"RETURN_AFTER_SETTLEMENT\",\"isoReasonCode\":\"AC04\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED, RETURNED);
        assertThat(jdbc.sql("SELECT (payload->'data'->'returnedAmount'->>'amountMinor')::int FROM pha_outbox WHERE tenant_id = ? AND event_type = ?")
                .param(tenant).param(RETURNED).query(Integer.class).single()).isEqualTo(12500);
    }

    @Test
    void anAcceptedRecallIsAnsweredAndFollowedByTheReturn() throws Exception {
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        String recall = "{\"reason\":\"DUPL\",\"caseReference\":\"CASE-0042\"}";
        mvc.perform(post("/hub/v1/payment-orders/" + e2e + ":recall").with(payments(tenant)).header("Idempotency-Key", "rk-1")
                        .contentType(MediaType.APPLICATION_JSON).content(recall))
                .andExpect(status().isAccepted()).andExpect(contract()).andExpect(jsonPath("$.status").value("REQUESTED"));
        mvc.perform(post("/hub/v1/payment-orders/" + e2e + ":recall").with(payments(tenant)).header("Idempotency-Key", "rk-1")
                        .contentType(MediaType.APPLICATION_JSON).content(recall))
                .andExpect(status().isAccepted()).andExpect(header().string("Idempotency-Replayed", "true"));
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED, RECALL_ANSWERED, RETURNED);
        assertThat(jdbc.sql("SELECT payload->'data'->>'answer' FROM pha_outbox WHERE tenant_id = ? AND event_type = ?")
                .param(tenant).param(RECALL_ANSWERED).query(String.class).single()).isEqualTo("ACCEPTED");
    }

    @Test
    void aRecallBeforeSettlementIsNotAllowed() throws Exception {
        script("{\"endToEndId\":\"%s\",\"scenario\":\"LATE_STATUS\",\"delaySeconds\":5}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        mvc.perform(post("/hub/v1/payment-orders/" + e2e + ":recall").with(payments(tenant)).header("Idempotency-Key", "rk-2")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"CUST\",\"caseReference\":\"CASE-0043\"}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("RECALL_NOT_ALLOWED"));
    }

    @Test
    void aPollOnlyHubStillYieldsTheFinalEvent() throws Exception {
        mode("{\"statusPush\":false}");
        submit().andExpect(status().isAccepted());
        await().atMost(WAIT).untilAsserted(() -> assertThat(events()).startsWith(ACK).endsWith(SETTLED));
    }

    /**
     * Review of #273, B1. Older open orders fill more than a round: five orders of this poll-only bank whose outcome stays
     * unknown (a hub that does not honour validUntil never makes "not found" final), and three of a pushing bank. Under
     * the old oldest-first scan with a batch of three, the newest order was never polled. Now it still gets its final
     * event, while the stuck orders stay open, back off, and stay without events.
     */
    @Test
    void newerPollOnlyOrdersStillGetTheirFinalEventWhileOldOrdersStayStuck() throws Exception {
        String pushBank = tenant + "-push";
        for (int i = 0; i < 3; i++) {
            String id = e2e + "P" + i;
            mvc.perform(post("/hub/v1/simulator/scripts").with(operator(pushBank)).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"endToEndId\":\"%s\",\"scenario\":\"LATE_STATUS\",\"delaySeconds\":60}".formatted(id)))
                    .andExpect(status().isNoContent());
            mvc.perform(post("/hub/v1/payment-orders").with(payments(pushBank)).header("Idempotency-Key", paymentId + "P" + i)
                    .contentType(MediaType.APPLICATION_JSON).content(instruction(paymentId + "P" + i, id, validUntil, 12500)))
                    .andExpect(status().isAccepted());
        }
        mode("{\"statusPush\":false,\"honoursValidUntil\":false}");
        for (int i = 0; i < 5; i++) {
            String id = e2e + "S" + i;
            script("{\"endToEndId\":\"%s\",\"scenario\":\"NOT_RECEIVED\"}".formatted(id));
            mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", paymentId + "S" + i)
                    .contentType(MediaType.APPLICATION_JSON).content(instruction(paymentId + "S" + i, id, validUntil, 12500)))
                    .andExpect(status().isGatewayTimeout());
        }
        submit().andExpect(status().isAccepted());

        await().atMost(WAIT).untilAsserted(() -> assertThat(events()).startsWith(ACK).endsWith(SETTLED));
        assertThat(jdbc.sql("SELECT DISTINCT payload->'data'->>'paymentId' FROM pha_outbox WHERE tenant_id = ?").param(tenant)
                .query(String.class).list()).containsExactly(paymentId);
        assertThat(jdbc.sql("SELECT state FROM pha_submission WHERE tenant_id = ? AND payment_id LIKE ?")
                .params(tenant, paymentId + "S%").query(String.class).list()).hasSize(5).containsOnly("UNCONFIRMED");
        assertThat(count("SELECT min(poll_attempts) FROM pha_submission WHERE tenant_id = ? AND payment_id LIKE '%S_'"))
                .as("every stuck order was polled and backed off").isGreaterThanOrEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theAcknowledgementSaysWhetherTheHubConsumesTheChannelHold(boolean consumesHold) throws Exception {
        mode("{\"consumesHold\":%s}".formatted(consumesHold));
        submit().andExpect(status().isAccepted()).andExpect(jsonPath("$.holdConsumedByHub").value(consumesHold));
    }

    @Test
    void anOrderWithoutAChannelHoldCarriesNoHoldAnswer() throws Exception {
        mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", paymentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(instruction(paymentId, e2e, validUntil, 12500).replace(",\"holdReference\":\"HLD-0001\"", "")))
                .andExpect(status().isAccepted()).andExpect(contract()).andExpect(jsonPath("$.holdConsumedByHub").doesNotExist());
    }

    /** The same SGD 125.00 order with no channel hold named. */
    ResultActions submitWithoutHold() throws Exception {
        return mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", paymentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(instruction(paymentId, e2e, validUntil, 12500).replace(",\"holdReference\":\"HLD-0001\"", "")))
                .andExpect(status().isAccepted()).andExpect(contract());
    }

    /** The hub holds the order pending, shown as the acknowledgement, so the first event is the pending one. */
    void holdPending() throws Exception {
        mvc.perform(post("/hub/v1/simulator/windows").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"state\":\"STAND_IN\",\"serviceLevels\":[\"INSTANT\"],\"durationSeconds\":600,\"pendingAs\":\"ACK\"}"))
                .andExpect(status().isNoContent());
    }

    void releasePending() throws Exception {
        mvc.perform(delete("/hub/v1/simulator/windows").with(operator(tenant))).andExpect(status().isOk());
    }

    /** The hold flag of every event of the given type, as it sits in the outbox; "absent" when the key is missing. */
    List<String> holdFlags(String eventType) {
        return jdbc.sql("SELECT coalesce(payload->'data'->>'holdConsumedByHub', 'absent') FROM pha_outbox WHERE tenant_id = ? AND event_type = ?")
                .params(tenant, eventType).query(String.class).list();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theStatusAnswerSaysWhetherTheHubConsumedTheChannelHold(boolean consumesHold) throws Exception {
        mode("{\"consumesHold\":%s}".formatted(consumesHold));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        query().andExpect(jsonPath("$.hubStatus").value("ACSC")).andExpect(jsonPath("$.holdConsumedByHub").value(consumesHold));
    }

    @Test
    void theStatusAnswerForAnOrderWithoutAChannelHoldCarriesNoHoldAnswer() throws Exception {
        submitWithoutHold();
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        query().andExpect(jsonPath("$.hubStatus").value("ACSC")).andExpect(jsonPath("$.holdConsumedByHub").doesNotExist());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theAcceptedEventSaysWhetherTheHubConsumedTheChannelHold(boolean consumesHold) throws Exception {
        mode("{\"consumesHold\":%s}".formatted(consumesHold));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        assertThat(holdFlags(ACCEPTED)).containsExactly(String.valueOf(consumesHold));
    }

    @Test
    void theAcceptedEventForAnOrderWithoutAChannelHoldCarriesNoHoldAnswer() throws Exception {
        submitWithoutHold();
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED);
        assertThat(holdFlags(ACCEPTED)).containsExactly("absent");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void thePendingEventSaysWhetherTheHubConsumedTheChannelHold(boolean consumesHold) throws Exception {
        mode("{\"consumesHold\":%s}".formatted(consumesHold));
        holdPending();
        submit().andExpect(status().isAccepted()).andExpect(jsonPath("$.ackStatus").value("PDNG"));
        awaitEvents(PENDING);
        assertThat(holdFlags(PENDING)).containsExactly(String.valueOf(consumesHold));
        query().andExpect(jsonPath("$.hubStatus").value("PDNG")).andExpect(jsonPath("$.holdConsumedByHub").value(consumesHold));
        releasePending();
        awaitEvents(PENDING, ACCEPTED, SENT, SETTLED);
    }

    @Test
    void thePendingEventForAnOrderWithoutAChannelHoldCarriesNoHoldAnswer() throws Exception {
        holdPending();
        submitWithoutHold().andExpect(jsonPath("$.ackStatus").value("PDNG"));
        awaitEvents(PENDING);
        assertThat(holdFlags(PENDING)).containsExactly("absent");
        query().andExpect(jsonPath("$.hubStatus").value("PDNG")).andExpect(jsonPath("$.holdConsumedByHub").doesNotExist());
        releasePending();
        awaitEvents(PENDING, ACCEPTED, SENT, SETTLED);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void noOtherEventTypeEverCarriesTheHoldAnswer(boolean consumesHold) throws Exception {
        mode("{\"consumesHold\":%s}".formatted(consumesHold));
        // Acknowledged, sent, settled and returned on one order; the order named a hold, so a leak would show.
        script("{\"endToEndId\":\"%s\",\"scenario\":\"RETURN_AFTER_SETTLEMENT\",\"isoReasonCode\":\"AC04\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, SENT, SETTLED, RETURNED);
        assertThat(holdFlags(ACCEPTED)).containsExactly(String.valueOf(consumesHold));
        for (String type : List.of(ACK, SENT, SETTLED, RETURNED)) {
            assertThat(holdFlags(type)).as(type).containsExactly("absent");
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aRejectedEventNeverCarriesTheHoldAnswer(boolean consumesHold) throws Exception {
        mode("{\"consumesHold\":%s}".formatted(consumesHold));
        script("{\"endToEndId\":\"%s\",\"scenario\":\"REJECT_AFTER_ACCEPT\",\"isoReasonCode\":\"AC04\"}".formatted(e2e));
        submit().andExpect(status().isAccepted());
        awaitEvents(ACK, ACCEPTED, REJECTED);
        assertThat(holdFlags(REJECTED)).containsExactly("absent");
    }

    // ---- idempotency, validUntil, tenancy, access --------------------------------------------------------------------

    @Test
    void aReplayReturnsTheFirstAnswerAndAChangedBodyIsRefused() throws Exception {
        String ref = com.jayway.jsonpath.JsonPath.read(submit().andExpect(status().isAccepted()).andReturn().getResponse()
                .getContentAsString(), "$.hubReference");
        submit(paymentId, validUntil, 12500).andExpect(status().isAccepted())
                .andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.hubReference").value(ref));
        submit(paymentId, validUntil, 99900).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", "another-key")
                        .contentType(MediaType.APPLICATION_JSON).content(instruction(paymentId, e2e, validUntil, 12500)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        assertThat(count("SELECT count(*) FROM pha_message_log WHERE tenant_id = ? AND kind = 'SUBMIT'")).isEqualTo(1);
        await().during(Duration.ofMillis(300)).atMost(WAIT).untilAsserted(() -> assertThat(events()).containsOnlyOnce(SETTLED));
    }

    @Test
    void aSubmissionPastValidUntilIsNeverForwarded() throws Exception {
        submit(paymentId, Instant.now().minusSeconds(10), 12500).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("VALID_UNTIL_PASSED"));
        query().andExpect(jsonPath("$.hubStatus").value("NOT_FOUND")).andExpect(jsonPath("$.final").value(true));
        assertThat(count("SELECT count(*) FROM pha_message_log WHERE tenant_id = ? AND kind = 'SUBMIT'")).isZero();
    }

    @Test
    void anotherTenantNeverSeesTheOrder() throws Exception {
        submit().andExpect(status().isAccepted());
        mvc.perform(get("/hub/v1/payment-orders/" + e2e).with(payments("bank-other"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.hubStatus").value("NOT_FOUND")).andExpect(jsonPath("$.submissionSeen").value(false));
    }

    @Test
    void theSimulatorNeedsItsOwnScopeAndTheHubNeedsHubScopes() throws Exception {
        mvc.perform(put("/hub/v1/simulator/mode").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/hub/v1/payment-orders/" + e2e).with(operator(tenant))).andExpect(status().isForbidden());
    }

    @Test
    void aSeededProxyResolvesAndAnUnknownOneIs404() throws Exception {
        mvc.perform(post("/hub/v1/proxy-lookups").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591112222\"}"))
                .andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.bankCode").value("DBSSSGSG"))
                .andExpect(jsonPath("$.maskedName").value("T** W** M***")).andExpect(jsonPath("$.registeredName").value("Tan Wei Ming"));
        mvc.perform(post("/hub/v1/proxy-lookups").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6500000000\"}"))
                .andExpect(status().isNotFound()).andExpect(contract());
    }

    // ---- PayNow proxy registration (#346) ----------------------------------------------------------------------

    static final String SATISH_MOBILE = """
            {"proxyType":"MOBILE","proxyValue":"+6591234567","customerId":"C-1001","accountId":"100-200001-1",
             "accountHolderName":"Satish Kumar"}""";

    ResultActions register(String key, String body) throws Exception {
        return mvc.perform(post("/hub/v1/proxy-registrations").with(payments(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions lookup(String type, String value) throws Exception {
        return mvc.perform(post("/hub/v1/proxy-lookups").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"proxyType\":\"%s\",\"proxyValue\":\"%s\"}".formatted(type, value)));
    }

    String registrationId(ResultActions r) throws Exception {
        return com.jayway.jsonpath.JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.registrationId");
    }

    @Test
    void satishRegistersHisMobileAndALookupThenResolvesItToHim() throws Exception {
        lookup("MOBILE", "+6591234567").andExpect(status().isNotFound()).andExpect(contract());

        ResultActions first = register("reg-1", SATISH_MOBILE).andExpect(status().isCreated()).andExpect(contract())
                .andExpect(header().string("Idempotency-Replayed", "false"))
                .andExpect(jsonPath("$.maskedName").value("S***** K****")).andExpect(jsonPath("$.customerId").value("C-1001"));
        String id = registrationId(first);

        lookup("MOBILE", "+6591234567").andExpect(status().isOk()).andExpect(contract())
                .andExpect(jsonPath("$.maskedName").value("S***** K****")).andExpect(jsonPath("$.bankCode").value("HORUSSGSG"))
                .andExpect(jsonPath("$.registeredName").value("Satish Kumar"));
        register("reg-1", SATISH_MOBILE).andExpect(status().isCreated()).andExpect(contract())
                .andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.registrationId").value(id));
        mvc.perform(get("/hub/v1/proxy-registrations").param("customerId", "C-1001").with(payments(tenant)))
                .andExpect(status().isOk()).andExpect(contract())
                .andExpect(jsonPath("$.registrations[0].registrationId").value(id))
                .andExpect(jsonPath("$.registrations.length()").value(1));
    }

    @Test
    void aProxyHeldHereOrAtAnotherBankIsRefusedWithItsOwnCode() throws Exception {
        register("reg-1", SATISH_MOBILE).andExpect(status().isCreated());

        register("reg-2", SATISH_MOBILE.replace("C-1001", "C-1002")).andExpect(status().isUnprocessableEntity()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("PROXY_ALREADY_REGISTERED"));
        register("reg-3", """
                {"proxyType":"NRIC","proxyValue":"S1234567D","customerId":"C-1001","accountId":"100-200001-1",
                 "accountHolderName":"Satish Kumar"}""").andExpect(status().isUnprocessableEntity()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("PROXY_REGISTERED_AT_OTHER_BANK"));
        register("reg-4", SATISH_MOBILE.replace("+6591234567", "91234567")).andExpect(status().isBadRequest()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        register("reg-1", SATISH_MOBILE.replace("100-200001-1", "100-200001-9")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
    }

    @Test
    void onlyTheOwnerRemovesTheProxyAndTheLookupThenFindsNothing() throws Exception {
        String id = registrationId(register("reg-1", SATISH_MOBILE).andExpect(status().isCreated()));

        mvc.perform(delete("/hub/v1/proxy-registrations/" + id).param("customerId", "C-1002").with(payments(tenant))
                        .header("Idempotency-Key", "rm-0"))
                .andExpect(status().isUnprocessableEntity()).andExpect(contract()).andExpect(jsonPath("$.code").value("PROXY_NOT_OWNED"));
        lookup("MOBILE", "+6591234567").andExpect(status().isOk());

        mvc.perform(delete("/hub/v1/proxy-registrations/" + id).param("customerId", "C-1001").with(payments(tenant))
                        .header("Idempotency-Key", "rm-1"))
                .andExpect(status().isNoContent()).andExpect(contract()).andExpect(header().string("Idempotency-Replayed", "false"));
        mvc.perform(delete("/hub/v1/proxy-registrations/" + id).param("customerId", "C-1001").with(payments(tenant))
                        .header("Idempotency-Key", "rm-1"))
                .andExpect(status().isNoContent()).andExpect(header().string("Idempotency-Replayed", "true"));
        mvc.perform(delete("/hub/v1/proxy-registrations/" + id).param("customerId", "C-1001").with(payments(tenant))
                        .header("Idempotency-Key", "rm-2"))
                .andExpect(status().isNotFound()).andExpect(contract()).andExpect(jsonPath("$.code").value("PROXY_REGISTRATION_NOT_FOUND"));
        lookup("MOBILE", "+6591234567").andExpect(status().isNotFound()).andExpect(contract());
        mvc.perform(get("/hub/v1/proxy-registrations").param("customerId", "C-1001").with(payments(tenant)))
                .andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.registrations.length()").value(0));
    }

    @Test
    void theSeedHasAnNricAndARenameMakesTheNextLookupDisagree() throws Exception {
        lookup("NRIC", "S1234567D").andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.maskedName").value("L** K** H**"));
        lookup("MOBILE", "+6591112222").andExpect(status().isOk()).andExpect(jsonPath("$.maskedName").value("T** W** M***"));

        mvc.perform(put("/hub/v1/simulator/proxies").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591112222\",\"maskedName\":\"T** W** L***\"}"))
                .andExpect(status().isNoContent());

        lookup("MOBILE", "+6591112222").andExpect(status().isOk()).andExpect(contract())
                .andExpect(jsonPath("$.maskedName").value("T** W** L***")).andExpect(jsonPath("$.bankCode").value("DBSSSGSG"));
        mvc.perform(post("/hub/v1/simulator:reset").with(operator(tenant))).andExpect(status().isNoContent());
        lookup("MOBILE", "+6591112222").andExpect(status().isOk()).andExpect(jsonPath("$.maskedName").value("T** W** M***"));
    }

    // ---- inbound credits (#275) ---------------------------------------------------------------------------------

    static final String CREDIT_SATISH = """
            {"accountId":"100-200001-1","amount":{"currency":"SGD","amountMinor":5000},
             "counterpartyNameMasked":"T** W** M***","serviceLevel":"INSTANT"}""";

    ResultActions credit(String body) throws Exception {
        return mvc.perform(post("/hub/v1/simulator/credits").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** SGD 50.00 arrives for Satish: one credit.received event keyed tenantId:accountId, with no payment behind it. */
    @Test
    void anIncomingCreditArrivesAsOneEventKeyedByTheAccount() throws Exception {
        credit(CREDIT_SATISH).andExpect(status().isAccepted()).andExpect(jsonPath("$.hubMessageId").exists());

        assertThat(events()).containsExactly("payment-hub.credit.received.v1");
        assertThat(jdbc.sql("SELECT event_key FROM pha_outbox WHERE tenant_id = ?").param(tenant).query(String.class).single())
                .isEqualTo(tenant + ":100-200001-1");
        assertThat(jdbc.sql("SELECT payload->>'subject' FROM pha_outbox WHERE tenant_id = ?").param(tenant).query(String.class).single())
                .isEqualTo("100-200001-1");
        assertThat(jdbc.sql("SELECT payload->'data'->'amount'->>'amountMinor' || ' ' || (payload->'data'->'amount'->>'currency') "
                        + "FROM pha_outbox WHERE tenant_id = ?").param(tenant).query(String.class).single()).isEqualTo("5000 SGD");
        assertThat(jdbc.sql("SELECT payload->'data'->>'counterpartyNameMasked' FROM pha_outbox WHERE tenant_id = ?").param(tenant)
                .query(String.class).single()).isEqualTo("T** W** M***");
        assertThat(jdbc.sql("SELECT jsonb_exists(payload->'data', 'paymentId') FROM pha_outbox WHERE tenant_id = ?").param(tenant)
                .query(Boolean.class).single()).isFalse();
    }

    @Test
    void theSameHubMessageIdTwiceIsOneEventAndAnotherTenantNeverSeesIt() throws Exception {
        String body = CREDIT_SATISH.replace("{\"accountId\"", "{\"hubMessageId\":\"msg-in-7\",\"accountId\"");
        credit(body).andExpect(status().isAccepted()).andExpect(jsonPath("$.hubMessageId").value("msg-in-7"));
        credit(body).andExpect(status().isAccepted());

        assertThat(events()).containsExactly("payment-hub.credit.received.v1");
        assertThat(jdbc.sql("SELECT count(*) FROM pha_outbox WHERE tenant_id = ? AND event_type = 'payment-hub.credit.received.v1'")
                .param(tenant + "-other").query(Integer.class).single()).isZero();
    }

    @Test
    void aBadCreditIsRefusedAndTheControlNeedsTheSimulateScope() throws Exception {
        credit("{\"accountId\":\"\",\"amount\":{\"currency\":\"ZZZ\",\"amountMinor\":0}}").andExpect(status().isBadRequest());
        credit("{\"accountId\":\"100-200001-1\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":5000},\"serviceLevel\":\"TELEPATHY\"}")
                .andExpect(status().isBadRequest());
        mvc.perform(post("/hub/v1/simulator/credits").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON).content(CREDIT_SATISH))
                .andExpect(status().isForbidden());
        assertThat(events()).isEmpty();
    }

    @Test
    void theLookupFaultScenesAnswerTimeoutUnavailableAndRateLimitThenClear() throws Exception {
        String[][] scenes = {{"TIMEOUT", "504", "HUB_TIMEOUT"}, {"UNAVAILABLE", "503", "HUB_UNAVAILABLE"},
                {"RATE_LIMITED", "429", "PROXY_LOOKUP_RATE_LIMITED"}};
        for (String[] scene : scenes) {
            mvc.perform(put("/hub/v1/simulator/lookup-fault").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"fault\":\"%s\"}".formatted(scene[0]))).andExpect(status().isNoContent());
            lookup("MOBILE", "+6591112222").andExpect(status().is(Integer.parseInt(scene[1]))).andExpect(contract())
                    .andExpect(jsonPath("$.code").value(scene[2]));
        }
        mvc.perform(put("/hub/v1/simulator/lookup-fault").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fault\":\"NONE\"}")).andExpect(status().isNoContent());
        lookup("MOBILE", "+6591112222").andExpect(status().isOk());
        mvc.perform(put("/hub/v1/simulator/lookup-fault").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"fault\":\"SLOW\"}")).andExpect(status().isBadRequest());
    }

    @Test
    void theDirectoryControlNeedsTheSimulateScopeAndRegistrationNeedsTheWriteScope() throws Exception {
        mvc.perform(put("/hub/v1/simulator/proxies").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591112222\",\"maskedName\":\"X\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/hub/v1/proxy-registrations").with(operator(tenant)).header("Idempotency-Key", "reg-x")
                        .contentType(MediaType.APPLICATION_JSON).content(SATISH_MOBILE))
                .andExpect(status().isForbidden());
        mvc.perform(put("/hub/v1/simulator/proxies").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6590000001\",\"maskedName\":\"N** E***\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void anotherTenantNeverSeesTheRegistration() throws Exception {
        register("reg-1", SATISH_MOBILE).andExpect(status().isCreated());

        mvc.perform(post("/hub/v1/proxy-lookups").with(payments(tenant + "-other")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591234567\"}"))
                .andExpect(status().isNotFound());
    }

    private com.horus.bap.paymenthubacl.application.port.out.MessageLog logWith(com.horus.bap.paymenthubacl.domain.model.SubmissionState state) {
        // The services build their own log over the same tables; the test does the same, as no bean of this type is published.
        var messageLog = new com.horus.bap.paymenthubacl.adapter.out.persistence.JdbcMessageLog(jdbc);
        messageLog.insert(new com.horus.bap.paymenthubacl.domain.model.Submission(tenant, paymentId, e2e,
                "7c9e6679-7425-40de-944b-e07fc1f90ae7", com.horus.bap.paymenthubacl.domain.model.ServiceLevel.INSTANT, validUntil,
                "hash", state, null, null, null, "corr-late"));
        return messageLog;
    }

    /** A late acknowledgement never sets back a closed state: a rejected submission stays rejected and is not polled. */
    @Test
    void aLateAcknowledgementDoesNotSetBackARejectedSubmission() {
        var messageLog = logWith(com.horus.bap.paymenthubacl.domain.model.SubmissionState.REJECTED);

        messageLog.updateState(tenant, paymentId, com.horus.bap.paymenthubacl.domain.model.SubmissionState.ACKNOWLEDGED, "HB-1", Instant.now());

        assertThat(column("state")).isEqualTo("REJECTED");
        assertThat(column("next_poll_at")).isNull();
    }

    /** The hub's first status was already final: the submission still becomes acknowledged, and is not polled again. */
    @Test
    void aSubmissionWhoseFirstStatusIsFinalStillBecomesAcknowledged() {
        var messageLog = logWith(com.horus.bap.paymenthubacl.domain.model.SubmissionState.SUBMITTING);
        messageLog.recordLastStatus(tenant, paymentId, com.horus.bap.paymenthubacl.domain.model.HubStatus.ACSC);

        messageLog.updateState(tenant, paymentId, com.horus.bap.paymenthubacl.domain.model.SubmissionState.ACKNOWLEDGED, "HB-1", Instant.now());

        assertThat(column("state")).isEqualTo("ACKNOWLEDGED");
        assertThat(column("next_poll_at")).isNull();
    }
}
