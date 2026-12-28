package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.commons.money.Money;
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
 * #311, #312: Satish Kumar (C-1001) schedules S$200.00 to Lim Mei Ling at DBS for a later date. Payments holds the order SCHEDULED and
 * the case waits. On the day payments activates the order and the case runs every check again from eligibility on, as a payment made
 * now: if the bank lowered his limit in between, the payment is refused with the same neutral reason as any other over-limit payment.
 * If he cancels first, the case ends REJECTED and nothing was checked, reserved or sent.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class ScheduledPaymentFlowTest {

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

    static RequestPostProcessor satish() {
        return ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private String schedule(String key, String extra) throws Exception {
        String body = "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":20000}," + extra + "}";
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private void send(String type, String id) {
        String event = "{\"specversion\":\"1.0\",\"id\":\"evt-" + type + "-" + id + "\",\"type\":\"" + type + "\",\"tenantid\":\"bank-a\","
                + "\"data\":{\"paymentId\":\"" + id + "\"}}";
        assertThat(events.handleMessage(event)).isEqualTo(OrderEventCorrelator.Result.CORRELATED);
    }

    private JsonNode read(String id) throws Exception {
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString());
    }

    /** The day is shown once the step-up rule asked nothing; the case then reads the order and listens (#740). */
    private void awaitWaiting(String id) {
        await("the case waits for its day").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(100))
                .until(() -> read(id).hasNonNull("scheduledFor"));
        processes.awaitListening(jdbc, id);
    }

    /** The M3 demo: asked for on one day, refused on the day it runs because the limit changed in between. */
    @Test
    void aLimitLoweredBetweenTheRequestAndTheDayRefusesThePaymentWithTheUsualReason() throws Exception {
        String id = schedule("k-sched-limit", "\"requestedExecutionDate\":\"2027-01-04\"");
        awaitWaiting(id);

        JsonNode waiting = read(id);
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING");
        assertThat(waiting.get("scheduledFor").asString()).isEqualTo("2027-01-04");
        assertThat(downstream.calls).containsOnlyOnce("createOrder").doesNotContain("validateOrder", "reserveLimit", "submitToHub");
        assertThat(downstream.orders.get(id).schedule().executionDate()).hasToString("2027-01-04");

        // The bank lowers his limit to S$100.00 before the day, then payments activates the order.
        downstream.limitCaps.put("SG_FAST", Money.ofMinor("SGD", 10_000));
        downstream.activate(id);
        send("payments.order.activated.v2", id);

        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(downstream.calls).containsSubsequence("createOrder", "validateOrder", "reserveLimit").doesNotContain("submitToHub");
    }

    /** #740: the customer lowers the amount of the plan while its first payment waits; the checks and the hub get the amount of the order. */
    @Test
    void anAmountChangedWhileThePaymentWaitsIsTheOneThatIsCheckedAndSent() throws Exception {
        String id = schedule("k-sched-amount", "\"requestedExecutionDate\":\"2027-01-04\"");
        awaitWaiting(id);
        downstream.limitCaps.put("SG_FAST", Money.ofMinor("SGD", 15_000)); // too low for the S$200.00 it was made with
        downstream.changeAmount(id, Money.ofMinor("SGD", 12_000));
        downstream.activate(id);
        send("payments.order.activated.v2", id);

        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("instructedAmount").get("amountMinor").asLong()).isEqualTo(12_000);
        assertThat(downstream.calls).containsSubsequence("validateOrder", "reserveLimit", "submitToHub");
    }

    @Test
    void aPlanThatEndsBeforeItsFirstPaymentIsRefusedWhenItIsMade() throws Exception {
        String body = "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":20000},\"requestedExecutionDate\":\"2027-01-04\","
                + "\"schedule\":{\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1,\"endDate\":\"2027-01-03\"}}}";
        MvcResult r = mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-sched-end")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(422);
        assertThat(r.getResponse().getContentAsString()).contains("VALIDATION_FAILED").contains("schedule.recurrence.endDate");
        assertThat(downstream.calls).doesNotContain("createOrder");
    }

    /** On the day, with the limit as it was, the same case is paid through the standard flow. */
    @Test
    void theDayComesAndTheSameChecksPassSoThePaymentIsSent() throws Exception {
        String id = schedule("k-sched-ok", "\"requestedExecutionDate\":\"2027-01-04\"");
        awaitWaiting(id);
        downstream.activate(id);
        send("payments.order.activated.v2", id);

        processes.awaitEnded(id);
        assertThat(read(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("createOrder", "validateOrder", "reserveLimit", "authorise", "submitToHub");
    }

    @Test
    void cancellingBeforeTheDayEndsTheCaseAndNothingIsCheckedOrSent() throws Exception {
        String id = schedule("k-sched-cancel", "\"requestedExecutionDate\":\"2027-01-04\"");
        awaitWaiting(id);
        send("payments.order.cancelled.v2", id);

        processes.awaitEnded(id);
        JsonNode done = read(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("SCHEDULE_CANCELLED");
        assertThat(downstream.calls).doesNotContain("validateOrder", "reserveLimit", "authorise", "submitToHub");
    }

    /** A repeat is sent to payments as a recurrence on the first order; the first order waits for its day like any other. */
    @Test
    void aRecurringPaymentSendsItsRecurrenceWithTheFirstOrder() throws Exception {
        String id = schedule("k-sched-recur", "\"requestedExecutionDate\":\"2027-01-04\",\"schedule\":{\"recurrence\":"
                + "{\"frequency\":\"MONTHLY\",\"interval\":1,\"count\":6}}");
        awaitWaiting(id);
        var s = downstream.orders.get(id).schedule();
        assertThat(s.frequency()).isEqualTo("MONTHLY");
        assertThat(s.interval()).isEqualTo(1);
        assertThat(s.count()).isEqualTo(6);
        assertThat(s.standingInstructionId()).isNull();
        send("payments.order.cancelled.v2", id);
        processes.awaitEnded(id);
    }
}
