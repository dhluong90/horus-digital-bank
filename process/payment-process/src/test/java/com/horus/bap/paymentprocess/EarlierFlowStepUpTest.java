package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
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
 * #716: a payment that was already on its way when the service is updated keeps the flow it started with. The flow here is the one from before
 * the update (a copy in {@code processes-before}), run by the code of today: the payment is still sent once, or ends unsent after five minutes.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S", "payment-process.hub-wait.pending-tick=PT1S",
        "payment-process.new-device.enabled=true",
        "horus.bpm.processes.definitions.locations[0]=classpath:processes-before/payment-order.bpmn",
        "horus.bpm.processes.definitions.locations[1]=classpath:processes/pay-eligibility-v1.bpmn",
        "horus.bpm.processes.definitions.locations[2]=classpath:processes/pay-account-validation-v1.bpmn",
        "horus.bpm.processes.definitions.locations[3]=classpath:processes/pay-hub-submit-v1.bpmn",
        "horus.bpm.processes.definitions.locations[4]=classpath:processes/pay-notify-v1.bpmn"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class EarlierFlowStepUpTest {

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

    /** The system clock, moved forward by a test that needs a day to pass. */
    static final class MovableClock extends Clock {
        volatile Duration ahead = Duration.ZERO;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.now().plus(ahead).truncatedTo(ChronoUnit.MICROS); // what PostgreSQL keeps
        }
    }

    static final MovableClock TIME = new MovableClock();

    /** iam stood in: when Satish bound the phone he pays from. */
    static final class FakeIam implements DeviceGateway {
        volatile Instant boundAt;

        @Override
        public Optional<DeviceFacts> deviceFacts(String tenantId, String partyId, String deviceId) {
            return Optional.of(new DeviceFacts(deviceId, "ACTIVE", boundAt));
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeDownstreams fakeDownstreams() {
            return new FakeDownstreams();
        }

        @Bean
        @Primary
        FakeIam fakeIam() {
            return new FakeIam();
        }

        @Bean
        @Primary
        Clock movableClock() {
            return TIME;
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
    @Autowired FakeIam iam;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;
    @Autowired JdbcClient jdbc;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        TIME.ahead = Duration.ZERO;
        downstream.reset();
        downstream.clock = TIME;
        downstream.screeningAnswer = ScreeningStatus.POSSIBLE_HIT;
        iam.boundAt = Instant.now().minus(Duration.ofDays(5));
        processes = new PaymentProcessDrain(cases, engine, json);
        jdbc.sql("delete from prc_payment_case").update();
    }

    @AfterEach
    void drain() {
        processes.drain();
        TIME.ahead = Duration.ZERO;
    }

    static RequestPostProcessor satish() {
        return ExchangedTokens.jwt("bank-a", "C-1001", j -> j.claim("device_id", "dev_satish")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    static String toMeiLing(long minor) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}";
    }

    /** Starts the payment and waits until payments holds the order and the process waits for the decision. */
    private String held(String key, String body) throws Exception {
        MvcResult r = processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(r.getResponse().getStatus()).as(r.getResponse().getContentAsString()).isEqualTo(202);
        String id = json.readTree(r.getResponse().getContentAsString()).get("paymentId").asString();
        await("order " + id + " held").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50))
                .until(() -> "PENDING_REVIEW".equals(downstream.statusOf(id, "none")));
        // The wait is armed, so the hold step is over: a test that moves the clock then never makes the engine repeat that step.
        awaitArmed(id, "review-tick");
        assertThat(downstream.waitingHolds).as("this definition waits, so it says so when it holds the order").contains(id);
        return id;
    }

    /** Waits until the process has reached this timer, so every step before it is over. */
    private void awaitArmed(String id, String timer) {
        String instance = cases.find("bank-a", id).orElseThrow().instanceId();
        await(timer + " of " + id).atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50)).until(() ->
                jdbc.sql("select count(*) from pre_timer where instance_id = :i and node_id = :n and status = 'DUE'")
                        .param("i", instance).param("n", timer).query(Integer.class).single() == 1);
    }

    /** Brings the beat of the wait forward until the process has asked payments for the order once more. */
    private void beat(String id) {
        String instance = cases.find("bank-a", id).orElseThrow().instanceId();
        int before = downstream.orderReads.getOrDefault(id, 0);
        await("beat of " + id).atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50)).until(() -> {
            jdbc.sql("update pre_timer set next_fire_at = :past where instance_id = :i and node_id = 'review-tick' and status = 'DUE' "
                    + "and next_fire_at > :soon").param("past", TIME.instant().minusSeconds(1).atOffset(ZoneOffset.UTC)).param("i", instance)
                    .param("soon", TIME.instant().plusSeconds(10).atOffset(ZoneOffset.UTC)).update();
            return downstream.orderReads.getOrDefault(id, 0) > before;
        });
    }

    private JsonNode read(String id) throws Exception {
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC)).andReturn()
                .getResponse().getContentAsString());
    }

    private JsonNode ended(String id) throws Exception {
        processes.awaitEnded(id);
        return read(id);
    }

    private void letGo(String id) {
        assertThat(downstream.approveRelease(id)).isTrue();
        beat(id);
    }

    private void awaitAsked(String id) {
        await("order " + id + " in PENDING_AUTH").atMost(Duration.ofSeconds(20)).pollInterval(Duration.ofMillis(50))
                .until(() -> "PENDING_AUTH".equals(downstream.statusOf(id, "none")));
        // The order changes before the process notes when the customer was asked: only the timer after it shows that the time runs.
        awaitArmed(id, "step-tick");
    }

    private void confirm(String id) {
        await("token delivered").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() ->
                mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(satish()).header("Idempotency-Key", "t-" + id)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn().getResponse()
                        .getStatus() == 202);
    }

    /** S$1,000.00 to Lim Mei Ling, let go on and waiting for Satish in the earlier flow. */
    private String waiting(String key) throws Exception {
        String id = held(key, toMeiLing(100_000));
        letGo(id);
        awaitAsked(id);
        assertThat(downstream.pinned).as("the earlier flow leaves the reservation to :authorise").doesNotContainKey(id);
        return id;
    }

    @Test
    void aPaymentWaitingAtTheUpdateIsSentOnceWhenConfirmed() throws Exception {
        String id = waiting("k-earlier-ok");
        TIME.ahead = Duration.ofMinutes(4);
        confirm(id);
        assertThat(ended(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.hubSubmissions).containsEntry(id, 1);
        assertThat(downstream.signedWith).hasSize(1);
    }

    @Test
    void aPaymentWaitingAtTheUpdateStillEndsAfterFiveMinutes() throws Exception {
        String id = waiting("k-earlier-late");
        TIME.ahead = Duration.ofMinutes(6);
        JsonNode done = ended(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("STEP_UP_EXPIRED");
        assertThat(downstream.calls).contains("releaseLimit").doesNotContain("submitToHub", "sign");
    }
}
