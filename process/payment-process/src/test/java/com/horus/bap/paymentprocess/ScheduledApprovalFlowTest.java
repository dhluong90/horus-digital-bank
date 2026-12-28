package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * D-122: the step-up rule runs once, when a payment for a later date is made, and the approval holds until its day. Satish Kumar (C-1001)
 * schedules a payment to Lim Mei Ling at DBS for 4 January 2027: he confirms it now, and on the day nobody is asked.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.step-up.timeout=PT8S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class ScheduledApprovalFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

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

    private static final String DAY = "2027-01-04";

    @Autowired MockMvc mvc;
    @Autowired FakeDownstreams downstream;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;
    @Autowired OrderEventCorrelator events;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    @AfterEach
    void drain() {
        processes.drain();
    }

    private String schedule(String key, long minor, String payeeId) throws Exception {
        String body = "{" + (payeeId == null ? "" : "\"payeeId\":\"" + payeeId + "\",") + "\"paymentType\":\"SG_FAST_ACCOUNT\","
                + "\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "},\"requestedExecutionDate\":\"" + DAY + "\"}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(StepUpWaitFlowTest.satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private JsonNode read(String id) throws Exception {
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(StepUpWaitFlowTest.satish())).andReturn().getResponse()
                .getContentAsString());
    }

    private void askedNow(String id) {
        await("the code is asked for when the payment is made").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100))
                .until(() -> "PENDING_AUTH".equals(read(id).get("status").asString()));
    }

    private void confirm(String id) {
        await("token delivered").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() ->
                mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(StepUpWaitFlowTest.satish())
                        .header("Idempotency-Key", "t-" + id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn().getResponse().getStatus() == 202);
    }

    private void waitsForItsDay(String id) {
        await("the payment waits for its day").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(100)).until(() -> {
            JsonNode now = read(id);
            return "PENDING".equals(now.get("status").asString()) && now.has("scheduledFor") && DAY.equals(now.get("scheduledFor").asString());
        });
        processes.awaitListening(jdbc, id);
    }

    private void theDayComes(String id) {
        downstream.activate(id);
        String event = "{\"specversion\":\"1.0\",\"id\":\"evt-day-" + id + "\",\"type\":\"payments.order.activated.v2\",\"tenantid\":\"bank-a\","
                + "\"data\":{\"paymentId\":\"" + id + "\"}}";
        assertThat(events.handleMessage(event)).isEqualTo(OrderEventCorrelator.Result.CORRELATED);
    }

    @Test
    void fromS1000TheCodeIsAskedWhenThePaymentIsMadeAndNotOnItsDay() throws Exception {
        String id = schedule("k-ahead-1000", 100_000, FakeDownstreams.SAVED_PAYEE);
        askedNow(id);
        assertThat(downstream.calls).doesNotContain("validateOrder", "reserveLimit", "submitToHub");
        confirm(id);
        waitsForItsDay(id);
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        // asked once, and on the day the checks still run
        assertThat(downstream.calls).containsOnlyOnce("requestAuthorisation", "sign", "submitToHub")
                .containsSubsequence("requestAuthorisation", "sign", "validateOrder", "reserveLimit", "authorise", "submitToHub");
        assertThat(downstream.sendChecks).as("the bank's stops are read before it goes").containsExactly(id);
    }

    /** Confirmed in December, blocked or switched off by the bank before 4 January: not sent, and Satish is told without the reason. */
    @ParameterizedTest
    @ValueSource(strings = {"PAYMENT_BLOCKED", "DIGITAL_PAYMENTS_FROZEN", "PAYMENT_TYPE_SUSPENDED"})
    void aPaymentConfirmedAheadIsNotSentWhenTheBankStoppedItBeforeItsDay(String stop) throws Exception {
        String id = schedule("k-ahead-stop-" + stop, 100_000, null);
        askedNow(id);
        confirm(id);
        waitsForItsDay(id);
        if ("PAYMENT_TYPE_SUSPENDED".equals(stop)) {
            downstream.suspendedTypes.add("SG_FAST_ACCOUNT");
        } else {
            downstream.partyStop = stop;
        }
        theDayComes(id);

        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo(stop);
        assertThat(downstream.calls).containsSubsequence("reserveLimit", "releaseLimit", "rejectOrder").doesNotContain("authorise", "submitToHub");
        assertThat(downstream.alerts).singleElement()
                .satisfies(a -> assertThat(a.message()).isEqualTo("Your payment was not completed and no funds were deducted."));
    }

    /** #653: a scheduled payment that needed no code is not checked against a later stop, as before. */
    @Test
    void aSmallScheduledPaymentIsSentAsBeforeWhenTheBankBlocksTheCustomerMeanwhile() throws Exception {
        String id = schedule("k-ahead-small-stop", 20_000, FakeDownstreams.SAVED_PAYEE);
        waitsForItsDay(id);
        downstream.partyStop = "PAYMENT_BLOCKED";
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.sendChecks).isEmpty();
    }

    /** #740: a first payment that needed no code when it was made, raised with one while it waited, is a confirmed one. */
    @Test
    void aSmallPaymentRaisedWhileItWaitedIsNotSentWhenTheBankBlockedTheCustomer() throws Exception {
        String id = schedule("k-ahead-raised-stop", 20_000, FakeDownstreams.SAVED_PAYEE);
        waitsForItsDay(id);
        downstream.changeAmount(id, com.horus.bap.commons.money.Money.ofMinor("SGD", 30_000));
        downstream.partyStop = "PAYMENT_BLOCKED";
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("reasonCode").asString()).isEqualTo("PAYMENT_BLOCKED");
        assertThat(downstream.calls).doesNotContain("submitToHub");
    }

    @Test
    void aNewPayeeIsConfirmedWhenThePaymentIsMadeAndNotOnItsDay() throws Exception {
        downstream.newPayees.add("pye_mei_ling");
        String id = schedule("k-ahead-new", 20_000, "pye_mei_ling");
        askedNow(id);
        confirm(id);
        waitsForItsDay(id);
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsOnlyOnce("requestAuthorisation", "sign", "submitToHub");
    }

    /** One cent to a payee that is not saved: the code is asked for when the payment is made, once, and not on its day (#762). */
    @Test
    void oneCentToAPayeeThatIsNotSavedIsConfirmedWhenItIsMadeAndNotOnItsDay() throws Exception {
        String id = schedule("k-ahead-cent", 1, null);
        askedNow(id);
        assertThat(downstream.calls).doesNotContain("validateOrder", "reserveLimit", "submitToHub");
        confirm(id);
        waitsForItsDay(id);
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsOnlyOnce("requestAuthorisation", "sign", "submitToHub");
    }

    @Test
    void aPaymentNobodyConfirmedEndsThenAndNeverReachesItsDay() throws Exception {
        String id = schedule("k-ahead-none", 100_000, null);
        askedNow(id);

        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("STEP_UP_EXPIRED");
        assertThat(downstream.calls).contains("expire", "sendAlert").doesNotContain("validateOrder", "reserveLimit", "submitToHub");
    }

    @Test
    void aSmallPaymentToAKnownPayeeIsNeverAskedForACode() throws Exception {
        String id = schedule("k-ahead-small", 20_000, FakeDownstreams.SAVED_PAYEE);
        waitsForItsDay(id);
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).doesNotContain("requestAuthorisation", "sign");
    }

    @Test
    void aPaymentForALaterDateIsNotAskedAboutAsARepeatOnItsDay() throws Exception {
        String id = schedule("k-ahead-repeat", 20_000, FakeDownstreams.SAVED_PAYEE);
        waitsForItsDay(id);
        // Satish paid the same payee the same amount by hand on that morning
        downstream.duplicateOf = new com.horus.bap.paymentprocess.application.port.out.DuplicateLookup.Earlier("pay_earlier", "SG_FAST_ACCOUNT",
                com.horus.bap.commons.money.Money.ofMinor("SGD", 20_000), "Lim M***", java.time.Instant.now().minusSeconds(120));
        theDayComes(id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).contains("validateOrder", "reserveLimit").containsOnlyOnce("submitToHub");
        // the trace says why he was not asked
        await("the decision reaches the trace").atMost(Duration.ofSeconds(20)).untilAsserted(() -> assertThat(downstream.ruleDecisionsOf(id))
                .filteredOn(d -> d.stage().equals("DUPLICATE_CHECK")).singleElement()
                .satisfies(d -> assertThat(d.ruleId()).isEqualTo("DUP-APPROVED-AHEAD")));
    }
}
