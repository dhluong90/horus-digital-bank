package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;
import com.horus.bap.paymentprocess.application.service.OrderEventCorrelator;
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
 * #674: Satish Kumar (C-1001) pays S$250.00 to Lim Mei Ling at DBS and the payment is held for a check. A payment the bank lets go passes
 * the checks that still apply and is sent once; a refused one, or one with no decision in time, ends as a normal refusal. No event is
 * needed for any of it: the process looks at the order again on its own beat, which these tests bring forward instead of waiting for.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S", "payment-process.hub-wait.pending-tick=PT1S",
        "payment-process.new-device.enabled=true"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class HeldPaymentFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final String SPEC = "api/openapi.yaml";
    static final String RELEASED = "payments.order.screened.v2";
    static final String BLOCKED = "payments.order.blocked.v2";
    static final String REFUSAL = "This payment cannot be made right now. Nothing was sent.";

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
    @Autowired OrderEventCorrelator events;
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
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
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

    private String held(String key) throws Exception {
        return held(key, toMeiLing(25_000));
    }

    private OrderEventCorrelator.Result event(String type, String id) {
        return events.handleMessage("{\"specversion\":\"1.0\",\"id\":\"evt-" + type + "-" + id + "\",\"type\":\"" + type
                + "\",\"tenantid\":\"bank-a\",\"data\":{\"paymentId\":\"" + id + "\"}}");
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

    private void assertSentOnce(String id) throws Exception {
        assertThat(ended(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.v2.get(id).status).isEqualTo("SETTLED");
        assertThat(downstream.hubSubmissions).containsEntry(id, 1);
        assertThat(downstream.calls).containsOnlyOnce("submitToHub", "reserveLimit", "validateOrder", "holdForReview");
        assertThat(downstream.screened).as("checked once, not again after the decision").containsExactly("Lim Mei Ling");
    }

    private void assertRefused(String id, String code) throws Exception {
        JsonNode c = ended(id);
        assertThat(c.get("status").asString()).isEqualTo("REJECTED");
        assertThat(c.get("reasonCode").asString()).isEqualTo(code);
        assertThat(downstream.hubSubmissions).doesNotContainKey(id);
        assertThat(downstream.calls).doesNotContain("submitToHub");
        assertThat(c.toString()).as("no internal reason in what the customer can read").doesNotContain("INTERNAL_REASON", "NOT_DECIDED");
    }

    @Test
    void aReleasedPaymentIsSentExactlyOnce() throws Exception {
        String id = held("k-released");
        assertThat(read(id).get("status").asString()).isEqualTo("PENDING");
        assertThat(downstream.calls).doesNotContain("submitToHub", "reserveLimit");

        assertThat(downstream.approveRelease(id)).isTrue();
        await().atMost(Duration.ofSeconds(10)).until(() -> event(RELEASED, id) == OrderEventCorrelator.Result.CORRELATED);

        assertSentOnce(id);
    }

    @Test
    void aRefusedPaymentEndsAsANormalRefusal() throws Exception {
        String id = held("k-refused");
        assertThat(downstream.approveRefusal(id)).isTrue();
        await().atMost(Duration.ofSeconds(10)).until(() -> event(BLOCKED, id) == OrderEventCorrelator.Result.CORRELATED);

        assertRefused(id, "PAYMENT_BLOCKED");
        assertThat(read(id).get("reasonMessage").asString()).isEqualTo(REFUSAL);
        assertThat(downstream.calls).doesNotContain("blockOrder", "rejectOrder");
    }

    /** Lets the held payment go without any event; the process finds out on its next beat. */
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

    @Test
    void nobodyDecidesFor24HoursAndThePaymentEndsAsTheSameRefusal() throws Exception {
        String id = held("k-undecided");
        TIME.ahead = Duration.ofHours(24).minusMinutes(5);
        beat(id);
        beat(id);
        assertThat(downstream.statusOf(id, "none")).isEqualTo("PENDING_REVIEW");
        assertThat(downstream.calls).doesNotContain("endUndecided");

        TIME.ahead = Duration.ofHours(24).plusMinutes(1);
        beat(id);

        assertRefused(id, "PAYMENT_BLOCKED");
        assertThat(read(id).get("reasonMessage").asString()).isEqualTo(REFUSAL);
        assertThat(downstream.internalReasons).containsEntry(id, "NOT_DECIDED_IN_TIME");
        assertThat(downstream.approveRelease(id)).as("a decision after the end is refused").isFalse();
        assertThat(downstream.approveRefusal(id)).isFalse();
    }

    /** Payments fixes the end when it holds the order, from the bank profile it runs with; the process has no figure of its own. */
    @Test
    void theEndOfTheWaitIsTheOnePaymentsGave() throws Exception {
        downstream.holdFor = Duration.ofHours(6);
        String id = held("k-six-hours");
        TIME.ahead = Duration.ofHours(6).minusMinutes(5);
        beat(id);
        beat(id);
        assertThat(downstream.statusOf(id, "none")).isEqualTo("PENDING_REVIEW");
        TIME.ahead = Duration.ofHours(6).plusMinutes(1);
        beat(id);
        assertRefused(id, "PAYMENT_BLOCKED");
    }

    @Test
    void aPaymentWithoutAKnownEndWaitsForTheDecision() throws Exception {
        downstream.holdFor = null;
        String id = held("k-no-end");
        TIME.ahead = Duration.ofDays(3);
        beat(id);
        beat(id);
        assertThat(downstream.statusOf(id, "none")).isEqualTo("PENDING_REVIEW");
        letGo(id);
        assertSentOnce(id);
        assertThat(downstream.calls).doesNotContain("endUndecided");
    }

    @Test
    void aReleaseJustBeforeTheEndCountsThoughTheProcessLooksAfterIt() throws Exception {
        String id = held("k-just-before");
        TIME.ahead = Duration.ofHours(24).minusSeconds(30);
        assertThat(downstream.approveRelease(id)).isTrue();
        TIME.ahead = Duration.ofHours(24).plusMinutes(1);
        assertSentOnce(id);
        assertThat(downstream.calls).doesNotContain("endUndecided");
    }

    @Test
    void aReleaseThatArrivesTogetherWithTheEndOfTheWaitWinsAndThePaymentIsSentOnce() throws Exception {
        String id = held("k-race");
        downstream.releasedBeforeExpiry = true;
        TIME.ahead = Duration.ofHours(24).plusMinutes(1);
        beat(id); // the look says nobody decided; the release gets there before the process ends the order
        beat(id);

        assertSentOnce(id);
        assertThat(downstream.calls).containsOnlyOnce("endUndecided");
        assertThat(downstream.internalReasons).doesNotContainKey(id);
    }

    @Test
    void anOutageOfPaymentsDuringTheWaitDoesNotLeaveThePaymentOpen() throws Exception {
        String id = held("k-outage");
        downstream.paymentsDown = true;
        beat(id);
        downstream.approveRelease(id);
        beat(id);
        downstream.paymentsDown = false;
        beat(id);
        assertSentOnce(id);
    }

    @Test
    void aStopPlacedDuringTheHoldRefusesTheReleasedPayment() throws Exception {
        String type = held("k-stop-type");
        downstream.suspendedTypes.add("SG_FAST_ACCOUNT");
        letGo(type);
        assertRefused(type, "PAYMENT_TYPE_SUSPENDED");
        assertThat(downstream.statusOf(type, "none")).isEqualTo("REJECTED");
        downstream.suspendedTypes.clear();

        for (String stop : new String[] {"DIGITAL_PAYMENTS_FROZEN", "PAYMENT_BLOCKED"}) {
            String id = held("k-stop-" + stop);
            downstream.partyStop = stop;
            letGo(id);
            assertRefused(id, stop);
            assertThat(downstream.statusOf(id, "none")).isEqualTo("REJECTED");
            downstream.partyStop = null;
        }
        assertThat(downstream.calls).doesNotContain("reserveLimit");
    }

    @Test
    void anAccountFrozenDuringTheHoldRefusesTheReleasedPayment() throws Exception {
        String id = held("k-account");
        downstream.accountStatuses.put(FakeDownstreams.EVERYDAY, "FROZEN");
        letGo(id);
        assertThat(ended(id).get("status").asString()).isEqualTo("REJECTED");
        assertThat(downstream.statusOf(id, "none")).isEqualTo("REJECTED");
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");
    }

    @Test
    void aCustomerSuspendedDuringTheHoldRefusesTheReleasedPayment() throws Exception {
        String id = held("k-party");
        downstream.forcePartySuspended = true;
        letGo(id);
        assertThat(ended(id).get("status").asString()).isEqualTo("REJECTED");
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");
    }

    @Test
    void aCoolingOffInForceAtTheReleaseRefusesThePayment() throws Exception {
        String id = held("k-cooling");
        iam.boundAt = Instant.now().minus(Duration.ofHours(1)); // he moved to a new phone meanwhile
        letGo(id);
        assertRefused(id, "COOLING_OFF_ACTIVE");
        assertThat(downstream.calls).doesNotContain("reserveLimit");
    }

    @Test
    void aDailyLimitReachedAtTheReleaseRefusesThePayment() throws Exception {
        String id = held("k-limit");
        downstream.limitExceeded = true;
        letGo(id);
        assertRefused(id, "LIMIT_EXCEEDED");
    }

    @Test
    void anOverseasRateThatExpiredDuringTheHoldSendsNothing() throws Exception {
        String id = held("k-rate", "{\"paymentType\":\"SG_SWIFT_OUT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"US\",\"beneficiary\":{\"name\":\"Jane Smith\","
                + "\"accountNumber\":\"123456789012\"},\"bank\":{\"bic\":\"CHASUS33\",\"name\":\"JPMorgan Chase\"},"
                + "\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFB\",\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":100000},"
                + "\"chargeBearer\":\"SHA\",\"purposeCode\":\"FAMT\"},\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":135000}}");
        downstream.rateExpired = true;
        letGo(id);
        awaitAsked(id);
        confirm(id);
        JsonNode c = ended(id);
        assertThat(c.get("status").asString()).isEqualTo("REJECTED");
        assertThat(c.get("reasonCode").asString()).isEqualTo("FX_QUOTE_EXPIRED");
        assertThat(downstream.hubSubmissions).doesNotContainKey(id);
        assertThat(downstream.calls).as("the reserved limit is given back").contains("releaseLimit");
    }

    @Test
    void aPayNowNameCheckThatExpiredDuringTheHoldRefusesThePayment() throws Exception {
        String id = held("k-lookup", "{\"paymentType\":\"SG_P2P\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY
                + "\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":2500}}");
        downstream.proxyLookupExpiresAt = Instant.now().minusSeconds(1);
        letGo(id);
        assertRefused(id, "PROXY_LOOKUP_EXPIRED");
    }

    private void confirm(String id) {
        await("token delivered").atMost(Duration.ofSeconds(10)).pollInterval(Duration.ofMillis(200)).until(() ->
                mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(satish()).header("Idempotency-Key", "t-" + id)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn().getResponse()
                        .getStatus() == 202);
    }

    /** D-147: S$1,000.00 needs Satish's confirmation. He is asked only after the release, two hours later, and then has the whole window. */
    @Test
    void aReleasedPaymentAsksForTheNormalConfirmationAndIsSentOnceConfirmed() throws Exception {
        String id = held("k-confirm", toMeiLing(100_000));
        assertThat(downstream.calls).doesNotContain("requestAuthorisation");
        TIME.ahead = Duration.ofHours(2);
        letGo(id);
        awaitAsked(id);
        TIME.ahead = Duration.ofHours(2).plusMinutes(4);
        JsonNode asked = read(id);
        assertThat(asked.get("status").asString()).isEqualTo("PENDING_AUTH");
        assertThat(asked.get("authentication").get("kind").asString()).isEqualTo("STEP_UP");
        assertThat(asked.get("authentication").get("reasonCode").asString()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(asked.get("authentication").size()).isEqualTo(2);
        confirm(id);
        assertSentOnce(id);
        assertThat(downstream.signedWith).containsExactly("sut_valid_faceid");
    }

    // ---- the wait for the customer after the release (#716, D-155) ----------------------------------------------------

    private static final String WAITS = "Your payment is waiting. Open the app to confirm it's you.";
    private static final String NOT_SENT = "The time to confirm has passed. Nothing was sent.";

    /** A payment of S$1,000.00 the bank let go on, waiting for Satish, who closed the app. */
    private String waiting(String key) throws Exception {
        String id = held(key, toMeiLing(100_000));
        letGo(id);
        awaitAsked(id);
        awaitArmed(id, "step-tick");
        return id;
    }

    private JsonNode toConfirm(RequestPostProcessor who) throws Exception {
        return json.readTree(mvc.perform(get("/process/v1/payments/held").with(who)).andExpect(openApi().isValid(SPEC)).andReturn()
                .getResponse().getContentAsString()).get("toConfirm");
    }

    private int token(String id, String key, RequestPostProcessor who) throws Exception {
        return mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(who).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn().getResponse().getStatus();
    }

    private java.util.List<String> told() {
        return downstream.alerts.stream().map(a -> a.message()).filter(m -> WAITS.equals(m) || NOT_SENT.equals(m)).toList();
    }

    @Test
    void aReleasedPaymentIsListedAndCanBeConfirmedUntilTwoHoursLater() throws Exception {
        String id = waiting("k-listed");
        JsonNode row = toConfirm(satish()).get(0);
        assertThat(row.get("paymentId").asString()).isEqualTo(id);
        assertThat(row.get("state").asString()).isEqualTo("WAITING");
        assertThat(row.get("debtorAccountId").asString()).isEqualTo(FakeDownstreams.EVERYDAY);
        assertThat(row.toString()).doesNotContainIgnoringCase("release").doesNotContainIgnoringCase("review");
        assertThat(downstream.pinned).containsKey(id);

        TIME.ahead = Duration.ofMinutes(118);
        confirm(id);
        assertSentOnce(id);
        assertThat(toConfirm(satish())).isEmpty();
        assertThat(told()).containsExactly(WAITS);
    }

    @Test
    void aReleasedPaymentNobodyConfirmsEndsAfterTwoHoursAndStaysListedForADay() throws Exception {
        String id = waiting("k-not-confirmed");
        TIME.ahead = Duration.ofHours(2).plusSeconds(1);
        assertThat(token(id, "t-too-late", satish())).as("too late, even before the process looks").isEqualTo(409);
        assertRefused(id, "STEP_UP_EXPIRED");
        assertThat(downstream.statusOf(id, "none")).isEqualTo("EXPIRED");
        assertThat(downstream.calls).containsOnlyOnce("releaseLimit").doesNotContain("sign");
        assertThat(toConfirm(satish()).get(0).get("state").asString()).isEqualTo("NOT_CONFIRMED");
        assertThat(told()).containsExactly(WAITS, NOT_SENT);
        assertThat(downstream.alerts).as("no second message about the same end").hasSize(2);

        TIME.ahead = Duration.ofHours(27);
        assertThat(toConfirm(satish())).isEmpty();
    }

    @Test
    void confirmingTwiceAtOnceSendsOnce() throws Exception {
        String id = waiting("k-twice");
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var start = new java.util.concurrent.CyclicBarrier(2);
            var answers = new java.util.ArrayList<java.util.concurrent.Future<Integer>>();
            for (String key : new String[] {"t-phone", "t-laptop"}) {
                answers.add(pool.submit(() -> {
                    start.await();
                    return token(id, key, satish());
                }));
            }
            for (var a : answers) {
                assertThat(a.get(20, java.util.concurrent.TimeUnit.SECONDS)).isIn(202, 409);
            }
        } finally {
            pool.shutdownNow();
        }
        assertSentOnce(id);
        assertThat(downstream.signedWith).hasSize(1);
    }

    @Test
    void anotherCustomerNeitherSeesNorConfirmsThePayment() throws Exception {
        String id = waiting("k-other");
        RequestPostProcessor rohan = ExchangedTokens.jwt("bank-a", "C-1002").authorities(new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
        assertThat(toConfirm(rohan)).isEmpty();
        assertThat(token(id, "t-rohan", rohan)).isEqualTo(404);
        assertThat(downstream.signedWith).isEmpty();
        confirm(id);
        assertSentOnce(id);
    }

    @Test
    void aBlockPlacedWhileThePaymentWaitsStopsItAfterTheConfirmation() throws Exception {
        String id = waiting("k-block");
        downstream.partyStop = "PAYMENT_BLOCKED";
        confirm(id);
        assertRefused(id, "PAYMENT_BLOCKED");
        assertThat(downstream.calls).containsSubsequence("sign", "releaseLimit", "rejectOrder").doesNotContain("authorise");
    }

    @Test
    void aSwitchedOffTypeAndALoweredLimitStopTheWaitingPaymentToo() throws Exception {
        String switched = waiting("k-switch");
        downstream.suspendedTypes.add("SG_FAST_ACCOUNT");
        confirm(switched);
        assertRefused(switched, "PAYMENT_TYPE_SUSPENDED");
        downstream.suspendedTypes.clear();

        String lowered = waiting("k-lowered");
        downstream.limitPositions.put("SG_FAST", new com.horus.bap.paymentprocess.domain.model.LimitPosition(
                com.horus.bap.commons.money.Money.ofMinor("SGD", 100_000), null, null, com.horus.bap.commons.money.Money.ofMinor("SGD", 50_000)));
        confirm(lowered);
        assertRefused(lowered, "LIMIT_EXCEEDED");
        assertThat(downstream.calls).contains("releaseLimit");
    }

    @Test
    void aRateThatEndsDuringTheWaitEndsThePaymentWithTheTextOfTheRate() throws Exception {
        downstream.validUntilIn = Duration.ofMinutes(10);
        String id = waiting("k-rate-ends");
        TIME.ahead = Duration.ofMinutes(10);
        assertRefused(id, "FX_QUOTE_EXPIRED");
        assertThat(downstream.calls).contains("releaseLimit").doesNotContain("sign");
        assertThat(told()).containsExactly(WAITS, NOT_SENT);
    }

    @Test
    void aReleaseWhoseEventWasMissedIsStillSentOnce() throws Exception {
        String id = held("k-released-no-event");
        downstream.approveRelease(id);
        beat(id);
        assertSentOnce(id);
    }

    @Test
    void aRefusalWhoseEventWasMissedStillEndsAsARefusal() throws Exception {
        String id = held("k-refused-no-event");
        downstream.approveRefusal(id);
        beat(id);
        assertRefused(id, "PAYMENT_BLOCKED");
    }
}
