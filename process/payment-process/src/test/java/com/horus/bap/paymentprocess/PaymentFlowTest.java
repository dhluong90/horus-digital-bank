package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The payment-order process end to end: the real Process Engine and Rule Engine on a real PostgreSQL, with payments (and
 * the payment hub behind it), ledger and customer stood in by {@link FakeDownstreams}. Amounts are Satish Kumar's (C-1001)
 * from the rule card: S$200.00 goes through, S$3,500.00 is declined by the pay-limits rule set before any reservation. The
 * hub wait reads the order on every engine beat here, queries after one second and marks the order unknown after one query.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S",
        "payment-process.hub-wait.pending-tick=PT1S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class PaymentFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final String SPEC = "api/openapi.yaml";

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired FakeDownstreams downstream;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired OrderEventCorrelator orderEvents;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    /** No payment of this test may still be running, and calling the shared fakes, when the next test starts. */
    @AfterEach
    void drain() {
        processes.drain();
    }

    static RequestPostProcessor satish() {
        return ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    static RequestPostProcessor rohan() {
        return ExchangedTokens.jwt("bank-a", "C-1002").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.read"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String body(long minor, String to) {
        return "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"creditorAccountId\":\""
                + to + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor
                + "},\"remittanceInformation\":{\"unstructured\":\"Top up savings\"}}";
    }

    private MvcResult start(String key, String body) throws Exception {
        return processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
    }

    /** Waits for the whole payment-order process to end (see {@link PaymentProcessDrain}), then reads the case. */
    private JsonNode awaitFinished(String paymentId) throws Exception {
        processes.awaitEnded(paymentId);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + paymentId).with(satish())).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void parentBpmnPassesLinter() throws Exception {
        String xml = new org.springframework.core.io.ClassPathResource("processes/payment-order.bpmn")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(new com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter().lintParent(xml))
                .isEmpty();
        String hub = new org.springframework.core.io.ClassPathResource("processes/pay-hub-submit-v1.bpmn")
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(new com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter().lintSubprocess(hub))
                .isEmpty();
    }

    @Test
    void theChannelOfTheStartRequestReachesTheLimitReservationAndAnUnknownOneIsRefused() throws Exception {
        // Given Satish pays SGD 200.00 from the mobile app: the payment BFF names the channel on the start request
        MvcResult accepted = start("k-chan", body(20_000, FakeDownstreams.SAVINGS).replaceFirst("\\}$", ",\"channel\":\"mobile\"}"));
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        awaitFinished(id);
        // Then the limit reservation sent MOBILE, so payments applies the MOBILE cap together with the ALL cap
        assertThat(downstream.limitChannels).containsExactly("MOBILE");

        // and a channel that is not MOBILE or WEB is refused before any payment is made
        MvcResult refused = start("k-chan-bad", body(20_000, FakeDownstreams.SAVINGS).replaceFirst("\\}$", ",\"channel\":\"ATM\"}"));
        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void aTransferWithinTheLimitCompletes() throws Exception {
        MvcResult accepted = start("k-200", body(20_000, FakeDownstreams.SAVINGS));
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        assertThat(accepted.getResponse().getHeader("Location")).isEqualTo("/process/v1/payments/" + id);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.at("/limitDecision/outcome").asString()).isEqualTo("ALLOW");
        assertThat(done.at("/limitDecision/ruleSet").asString()).isEqualTo("pay-limits");
        assertThat(done.at("/limitDecision/ruleSetVersion").asInt()).isEqualTo(1);
        // The hub settles it; nothing is posted in the ledger by this process and the hub is called once.
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "submitToHub", "sendAlert");
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));
    }

    private static com.horus.bap.paymentprocess.domain.model.LimitPosition position(long reserved, Long bankDaily, Long bankPerPayment) {
        return new com.horus.bap.paymentprocess.domain.model.LimitPosition(sgd(reserved), bankDaily == null ? null : sgd(bankDaily),
                bankPerPayment == null ? null : sgd(bankPerPayment), null);
    }

    private static com.horus.bap.commons.money.Money sgd(long minor) {
        return com.horus.bap.commons.money.Money.ofMinor("SGD", minor);
    }

    /** #716: only a payment that waited is checked again; one that was never held and needs no code goes straight to the authorisation. */
    @Test
    void aPaymentThatWasNeverHeldAndNeedsNoCodeIsSentWithoutALastCheck() throws Exception {
        String id = json.readTree(start("k-direct", body(20_000, FakeDownstreams.SAVINGS)).getResponse().getContentAsString())
                .get("paymentId").asString();

        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");

        assertThat(downstream.sendChecks).isEmpty();
        assertThat(downstream.calls).containsSubsequence("reserveLimit", "authorise", "submitToHub");
        assertThat(downstream.calls.subList(downstream.calls.indexOf("reserveLimit"), downstream.calls.indexOf("submitToHub")))
                .containsExactly("reserveLimit", "authorise");
    }

    /** #628: the bank caps one transfer at S$200; the rule set would allow S$3,000. */
    @Test
    void aBankCapForOnePaymentIsNamedAsSuchWithWhatCanReallyBeSent() throws Exception {
        downstream.reserveRefusal = new com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Exceeded("PER_PAYMENT_LIMIT_EXCEEDED",
                "This payment is over the SGD 200.00 limit for a single payment of this type.");
        downstream.limitPositions.put("INTERNAL_TRANSFER", position(0, 500_000L, 20_000L));

        String id = json.readTree(start("k-cap-one", body(21_000, FakeDownstreams.SAVINGS)).getResponse().getContentAsString())
                .get("paymentId").asString();
        JsonNode done = awaitFinished(id);

        assertThat(done.get("reasonCode").asString()).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(done.at("/limit/perPayment/amountMinor").asLong()).isEqualTo(20_000);
        assertThat(done.at("/limit/sendable/amountMinor").asLong()).isEqualTo(20_000);
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));
    }

    /** #628: the bank caps the day at S$200 and S$190 is used, so S$15 is refused with S$10 left, not the rule set's S$3,000. */
    @Test
    void aBankCapForTheDayGivesItsOwnFigures() throws Exception {
        downstream.reserveRefusal = new com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Exceeded("LIMIT_EXCEEDED",
                "This payment is over your daily limit of SGD 200.00 for this type of payment. You have SGD 10.00 left today.");
        downstream.limitPositions.put("INTERNAL_TRANSFER", position(19_000, 20_000L, 20_000L));

        JsonNode done = awaitFinished(json.readTree(start("k-cap-day", body(1_500, FakeDownstreams.SAVINGS)).getResponse()
                .getContentAsString()).get("paymentId").asString());

        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(done.at("/limit/daily/amountMinor").asLong()).isEqualTo(20_000);
        assertThat(done.at("/limit/usedToday/amountMinor").asLong()).isEqualTo(19_000);
        assertThat(done.at("/limit/remaining/amountMinor").asLong()).isEqualTo(1_000);
        assertThat(done.at("/limit/sendable/amountMinor").asLong()).isEqualTo(1_000);
        assertThat(done.at("/limit").has("ownLimit")).isFalse();
    }

    /** #628: Satish set S$30 a day himself, under the bank's S$5,000; the refusal says it is his own, so the app can offer to change it. */
    @Test
    void theCustomersOwnLimitIsToldAsHisOwn() throws Exception {
        downstream.limitCaps.put("INTERNAL_TRANSFER", sgd(3_000));

        String id = json.readTree(start("k-own-limit", body(4_100, FakeDownstreams.SAVINGS)).getResponse().getContentAsString())
                .get("paymentId").asString();
        JsonNode done = awaitFinished(id);

        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(done.at("/limit/daily/amountMinor").asLong()).isEqualTo(3_000);
        assertThat(done.at("/limit/sendable/amountMinor").asLong()).isEqualTo(3_000);
        assertThat(done.at("/limit/ownLimit").asBoolean()).isTrue();
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));
    }

    /** #628: the rule set declines S$3,500 at S$3,000 a day, but the bank's cap for one payment is S$200: that is what is told. */
    @Test
    void aDeclineByTheRuleSetStillTellsTheLowerBankCap() throws Exception {
        downstream.limitPositions.put("INTERNAL_TRANSFER", position(0, null, 20_000L));

        JsonNode done = awaitFinished(json.readTree(start("k-rule-cap", body(350_000, FakeDownstreams.SAVINGS)).getResponse()
                .getContentAsString()).get("paymentId").asString());

        assertThat(done.get("reasonCode").asString()).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(done.get("reasonMessage").asString()).contains("SGD 200.00").doesNotContain("day");
        assertThat(done.at("/limit/sendable/amountMinor").asLong()).isEqualTo(20_000);
    }

    /** #628: when payments cannot say which limits apply the payment stays refused and no figure is given. */
    @Test
    void aRefusalWhoseLimitsCannotBeReadGivesNoFigure() throws Exception {
        downstream.limitExceeded = true;
        downstream.limitsUnknown = true;

        JsonNode done = awaitFinished(json.readTree(start("k-unknown", body(20_000, FakeDownstreams.SAVINGS)).getResponse()
                .getContentAsString()).get("paymentId").asString());

        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(done.has("limit")).isFalse();
    }

    @Test
    void aTransferOverTheDailyLimitIsDeclinedBeforeAnyReservation() throws Exception {
        MvcResult accepted = start("k-3500", body(350_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(done.at("/limitDecision/outcome").asString()).isEqualTo("DECLINE");
        assertThat(done.at("/limitDecision/ruleId").asString()).isEqualTo("LIM-INT-DAILY");
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship", "rejectOrder", "sendAlert");
        // The S$3,500 order is the day's only one: S$0 used, the whole S$3,000 left, reset at the next Singapore midnight.
        assertThat(done.at("/limit/daily/currency").asString()).isEqualTo("SGD");
        assertThat(done.at("/limit/daily/amountMinor").asLong()).isEqualTo(300_000);
        assertThat(done.at("/limit/usedToday/amountMinor").asLong()).isEqualTo(0);
        assertThat(done.at("/limit/remaining/amountMinor").asLong()).isEqualTo(300_000);
        java.time.ZonedDateTime resets = java.time.Instant.parse(done.at("/limit/resetsAt").asString()).atZone(java.time.ZoneId.of("Asia/Singapore"));
        assertThat(resets.toLocalTime()).isEqualTo(java.time.LocalTime.MIDNIGHT);
        assertThat(resets.toInstant()).isAfter(java.time.Instant.now());
        assertThat(resets.toInstant()).isBefore(java.time.Instant.now().plus(java.time.Duration.ofHours(24).plusSeconds(1)));
    }

    @Test
    void aRefusedChannelHoldRejectsThePaymentAndReleasesTheLimit() throws Exception {
        // Within the S$3,000 daily limit but above what the account holds: a distinct reason from LIMIT_EXCEEDED.
        downstream.everydayBalanceMinor = 100_000;
        MvcResult accepted = start("k-2000", body(200_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "releaseLimit", "rejectOrder", "sendAlert");
    }

    @Test
    void aSuspendedPartyIsRejectedBeforeTheHub() throws Exception {
        downstream.forcePartySuspended = true;
        MvcResult suspended = start("k-susp", body(10_000, FakeDownstreams.SAVINGS));
        String suspId = json.readTree(suspended.getResponse().getContentAsString()).get("paymentId").asString();
        JsonNode suspDone = awaitFinished(suspId);
        assertThat(suspDone.get("status").asString()).isEqualTo("REJECTED");
        assertThat(suspDone.get("reasonCode").asString()).isEqualTo("CUSTOMER_NOT_ELIGIBLE");
        assertThat(downstream.calls).containsExactly("partyFacts", "createOrder", "partyFacts", "rejectOrder", "sendAlert");
    }

    @Test
    void aHubRejectionReleasesTheLimitAndRejectsWithTheIsoReason() throws Exception {
        downstream.hub = FakeDownstreams.Hub.REJECT_AC04;
        MvcResult accepted = start("k-ac04", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("AC04");
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "submitToHub", "releaseLimit", "sendAlert");
    }

    @Test
    void aNameMismatchRefusalKeepsTheCanonicalReasonNotTheIsoCode() throws Exception {
        downstream.hub = FakeDownstreams.Hub.REJECT_BE01;
        MvcResult accepted = start("k-be01", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("NAME_MISMATCH");
    }

    @Test
    void aLostStatusIsRecoveredByAQueryNeverByASecondSubmission() throws Exception {
        downstream.hub = FakeDownstreams.Hub.LOST_STATUS;
        MvcResult accepted = start("k-lost", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsExactly(
                "partyFacts", "createOrder", "partyFacts", "accountFacts", "accountRelationship", "accountFacts",
                "validateOrder", "accountFacts", "accountFacts", "partyFacts", "accountRelationship", "accountRelationship",
                "reserveLimit", "authorise", "submitToHub", "hubQuery", "sendAlert");
    }

    @Test
    void aPendingOrderIsNotQueriedAndCompletesWhenTheHubAccepts() throws Exception {
        downstream.hub = FakeDownstreams.Hub.PENDING_UNTIL_ACCEPTED;
        MvcResult accepted = start("k-pdng", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        // The first read finds the order pending (PDNG), so the wait moves to the slow beat; the settled event ends it.
        await("hub wait of " + id + " marked pending").atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100))
                .until(() -> jdbc.sql("SELECT count(*) FROM pre_instance WHERE tenant_id = 'bank-a' "
                        + "AND definition_key = 'pay-hub-submit-v1' AND variables->'wait'->>'pending' = 'true' AND parent_instance_id = "
                        + "(SELECT instance_id FROM prc_payment_case WHERE payment_id = ?)")
                        .param(id).query(Long.class).single() > 0);
        String settled = """
                {"specversion":"1.0","id":"evt_%s","source":"/horus/dbk/payments","type":"payments.order.settled.v2",
                "subject":"%s","tenantid":"bank-a","data":{"paymentId":"%s","status":"SETTLED"}}
                """.formatted(id, id, id);
        downstream.hubAccepts(id);
        assertThat(orderEvents.handleMessage(settled)).isEqualTo(OrderEventCorrelator.Result.CORRELATED);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).doesNotContain("hubQuery", "markUnknown").containsOnlyOnce("submitToHub");
    }

    @Test
    void aStatusTheHubNeverGivesGoesToRepairAsUnknown() throws Exception {
        downstream.hub = FakeDownstreams.Hub.SILENT;
        MvcResult accepted = start("k-repair", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        assertThat(awaitStage(id, "REPAIR")).isEqualTo("REPAIR");
        assertThat(downstream.calls).containsSubsequence("submitToHub", "hubQuery", "markUnknown")
                .containsOnlyOnce("submitToHub").doesNotContain("rejectOrder", "releaseLimit");
    }

    @Test
    void aNeverSubmittedOrderGoesToRepair() throws Exception {
        downstream.hub = FakeDownstreams.Hub.UNAVAILABLE;
        MvcResult accepted = start("k-unsubmitted", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();

        assertThat(awaitStage(id, "REPAIR")).isEqualTo("REPAIR");
        String instanceId = jdbc.sql("SELECT instance_id FROM prc_payment_case WHERE payment_id = ?").param(id)
                .query(String.class).single();
        String reason = jdbc.sql("SELECT variables->'hub'->>'reasonCode' FROM pre_instance WHERE tenant_id = 'bank-a' AND id = ?")
                .param(instanceId).query(String.class).single();
        assertThat(reason).isEqualTo(com.horus.bap.paymentprocess.application.service.OrderV2StepsService.HUB_NOT_SUBMITTED);
        String child = jdbc.sql("SELECT status FROM pre_instance WHERE tenant_id = 'bank-a' AND parent_instance_id = ? "
                + "AND definition_key = 'pay-hub-submit-v1'").param(instanceId).query(String.class).single();
        assertThat(child).isNotEqualTo("RUNNING");
        assertThat(downstream.calls).contains("submitToHub").doesNotContain("hubQuery", "markUnknown", "rejectOrder",
                "releaseLimit");
    }

    private String awaitStage(String paymentId, String wanted) {
        return await("stage " + wanted + " of " + paymentId).atMost(Duration.ofSeconds(40)).pollInterval(Duration.ofMillis(100))
                .until(() -> jdbc.sql("SELECT stage FROM prc_payment_case WHERE payment_id = ?").param(paymentId)
                        .query(String.class).single(), wanted::equals);
    }

    @Test
    void theSameKeyReturnsTheSameAnswerAndStartsOneProcess() throws Exception {
        long casesBefore = jdbc.sql("SELECT count(*) FROM prc_payment_case").query(Long.class).single();
        MvcResult first = start("k-replay", body(10_000, FakeDownstreams.SAVINGS));
        MvcResult second = start("k-replay", body(10_000, FakeDownstreams.SAVINGS));
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        String id = json.readTree(first.getResponse().getContentAsString()).get("paymentId").asString();
        awaitFinished(id);
        assertThat(jdbc.sql("SELECT count(*) FROM prc_payment_case").query(Long.class).single()).isEqualTo(casesBefore + 1);
        assertThat(downstream.calls.stream().filter("createOrder"::equals).count()).isEqualTo(1);
    }

    @Test
    void theSameKeyWithAnotherBodyIsRefused() throws Exception {
        MvcResult first = start("k-mismatch", body(10_000, FakeDownstreams.SAVINGS));
        awaitFinished(json.readTree(first.getResponse().getContentAsString()).get("paymentId").asString());
        MvcResult other = start("k-mismatch", body(10_100, FakeDownstreams.SAVINGS));
        assertThat(other.getResponse().getStatus()).isEqualTo(422);
        assertThat(other.getResponse().getContentAsString()).contains("IDEMPOTENCY_KEY_REUSE_MISMATCH");
    }

    @Test
    void anAccountThatIsNotTheCallersIsRefused() throws Exception {
        mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-other")
                        .contentType(MediaType.APPLICATION_JSON).content(body(10_000, "100-300001-5")))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_OWNED"))
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aStartRefusedAtOnceLeavesNothingUnderItsKey() throws Exception {
        mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-refused-now")
                        .contentType(MediaType.APPLICATION_JSON).content(body(10_000, "100-300001-5")))
                .andExpect(status().isUnprocessableEntity());

        mvc.perform(get("/process/v1/payments/requests/k-refused-now").with(satish())).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("NONE"));
    }

    @Test
    void anAcceptedStartWhoseOrderIsRefusedLaterReadsStartedAndThePaymentReadsAsRefused() throws Exception {
        downstream.reserveRefusal = new com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Exceeded("LIMIT_EXCEEDED",
                "This payment would take today's total above your daily limit.");
        MvcResult accepted = start("k-refused-later", body(350_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("REJECTED");

        mvc.perform(get("/process/v1/payments/requests/k-refused-later").with(satish())).andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("STARTED")).andExpect(jsonPath("$.paymentId").value(id));
    }

    @Test
    void anotherCustomerCannotReadTheCase() throws Exception {
        MvcResult accepted = start("k-private", body(10_000, FakeDownstreams.SAVINGS));
        String id = json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
        awaitFinished(id);
        mvc.perform(get("/process/v1/payments/" + id).with(rohan())).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_NOT_FOUND")).andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aCallWithoutTheScopeIsRefused() throws Exception {
        mvc.perform(post("/process/v1/payments").with(rohan()).header("Idempotency-Key", "k-noscope")
                .contentType(MediaType.APPLICATION_JSON).content(body(10_000, FakeDownstreams.SAVINGS))).andExpect(status().isForbidden());
    }
}
