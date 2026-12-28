package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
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
 * #304: Mei Ling (C-1001) sends SGD 500.00 to a payee. A payee the fraud adapter scores low goes through untouched. A payee on the mule
 * list scores past the hold cut-off: the payment is held for a call-back with its limit reservation kept, and the case shows only when the
 * bank will call and when it cancels. An operator releasing it lets the payment go on; cancelling it, or the hold running out, rejects it
 * with neutral wording. Payments and the fraud adapter are stood in.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S", "payment-process.hub-wait.pending-tick=PT1S",
        "payment-process.scam.enabled=true"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class ScamHoldFlowTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final String SPEC = "api/openapi.yaml";
    static final String PHONE = "dev_old";
    static final String PAYEE = "pye_01JD0000000000000000000001";

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
    }

    /** iam stood in: the phone was bound five days ago, so the new-device signal is lit (under seven days). */
    static final class FakeIam implements DeviceGateway {
        @Override
        public Optional<DeviceFacts> deviceFacts(String tenantId, String partyId, String deviceId) {
            return Optional.of(new DeviceFacts(deviceId, "ACTIVE", Instant.now().minus(Duration.ofDays(400))));
        }
    }

    /**
     * The fraud adapter stood in: one score for every payee, but it refuses a payee the way the real contract does (#717): a scheme in upper
     * snake case and a non-empty value, and an account needs its number.
     */
    static final class FakeFraud implements FraudGateway {
        volatile Risk risk = new Risk(5, false, List.of());
        volatile int asked;
        final List<String> payees = new java.util.concurrent.CopyOnWriteArrayList<>();

        @Override
        public Risk assess(String tenantId, String idempotencyKey, String partyId, String accountId, String bankCode, Money amount) {
            return assessPayee(tenantId, idempotencyKey, partyId, "ACCOUNT", accountId, bankCode, amount);
        }

        @Override
        public Risk assessPayee(String tenantId, String idempotencyKey, String partyId, String scheme, String value, String bankCode,
                                Money amount) {
            if (scheme == null || !scheme.matches("^[A-Z][A-Z0-9_]*$") || value == null || value.isBlank() || value.length() > 64) {
                throw new IllegalArgumentException("the fraud adapter refuses the payee (400): scheme=" + scheme);
            }
            asked++;
            payees.add(scheme + "|" + value);
            return risk;
        }
    }

    /** Payments' hold stood in: HELD until the test decides, EXPIRED when asked to settle past its time. */
    static final class FakeHolds implements CallBackHoldGateway {
        final Map<String, Hold> holds = new ConcurrentHashMap<>();
        final Map<String, Integer> scores = new ConcurrentHashMap<>();
        volatile boolean expireOnNextSettle;

        @Override
        public Hold open(String tenantId, String key, String paymentId, String partyId, String reservationId, Money amount, int score,
                         List<String> signals, Instant callBackBy, Instant holdExpiresAt) {
            scores.put(paymentId, score);
            return holds.computeIfAbsent(paymentId, id -> new Hold("HELD", callBackBy, holdExpiresAt));
        }

        @Override
        public Hold settle(String tenantId, String paymentId) {
            Hold h = holds.get(paymentId);
            if (h != null && "HELD".equals(h.status()) && expireOnNextSettle) {
                h = decide(paymentId, "EXPIRED");
            }
            return h;
        }

        Hold decide(String paymentId, String status) {
            return holds.compute(paymentId, (id, h) -> new Hold(status, h.callBackBy(), h.holdExpiresAt()));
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
        FakeFraud fakeFraud() {
            return new FakeFraud();
        }

        @Bean
        @Primary
        FakeHolds fakeHolds() {
            return new FakeHolds();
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
    @Autowired FakeFraud fraud;
    @Autowired FakeHolds holds;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;
    @Autowired org.springframework.jdbc.core.simple.JdbcClient jdbc;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
        downstream.proxyScheme = "MOBILE";
        downstream.proxyValue = "+6591234567";
        fraud.risk = new FraudGateway.Risk(5, false, List.of());
        fraud.asked = 0;
        fraud.payees.clear();
        holds.holds.clear();
        holds.scores.clear();
        holds.expireOnNextSettle = false;
        processes = new PaymentProcessDrain(cases, engine, json);
        jdbc.sql("delete from prc_payment_case").update();
    }

    @AfterEach
    void drain() {
        processes.drain();
    }

    private static RequestPostProcessor meiLing() {
        return ExchangedTokens.jwt("bank-a", "C-1001", j -> j.claim("device_id", PHONE))
                .authorities(new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                        new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toSavedPayee(long minor) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"payeeId\":\"" + PAYEE
                + "\",\"creditorAccount\":{\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Lim Mei Ling\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "}}";
    }

    private String start(String key, long minor) throws Exception {
        MvcResult accepted = processes.track(mvc.perform(post("/process/v1/payments").with(meiLing()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(toSavedPayee(minor))).andReturn());
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private JsonNode read(String id) throws Exception {
        return json.readTree(mvc.perform(get("/process/v1/payments/" + id).with(meiLing())).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString());
    }

    private JsonNode finished(String id) throws Exception {
        processes.awaitEnded(id);
        return read(id);
    }

    private void awaitHeld(String id) throws Exception {
        long until = System.currentTimeMillis() + 20_000;
        while (!holds.holds.containsKey(id) && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        assertThat(holds.holds).containsKey(id);
    }

    @Test
    void SCAM_304_aPayeeTheAdapterScoresLowGoesThroughWithoutAHold() throws Exception {
        JsonNode done = finished(start("k-low", 50_000));
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(fraud.asked).isEqualTo(1);
        assertThat(holds.holds).isEmpty();
        assertThat(done.has("hold")).isFalse();
    }

    @Test
    void SCAM_304_aMuleListedPayeeIsHeldWithTheReservationKeptAndTheCaseShowsOnlyTheTimes() throws Exception {
        fraud.risk = new FraudGateway.Risk(95, true, List.of("MULE_LISTED"));
        String id = start("k-mule", 50_000);
        awaitHeld(id);

        JsonNode held = read(id);
        assertThat(held.get("status").asString()).isEqualTo("PENDING");
        assertThat(Instant.parse(held.at("/hold/callBackBy").asString())).isAfter(Instant.now());
        assertThat(Instant.parse(held.at("/hold/holdExpiresAt").asString())).isAfter(Instant.parse(held.at("/hold/callBackBy").asString()));
        // Mule listed (100) plus a risk score of 95 (40) is far over the cut-off; the case gives no number, signal or reason.
        // The payment id is a random ULID; it may spell one of the words by chance, so it is left out of the scan.
        assertThat(held.toString().replace(id, "<id>").toLowerCase()).doesNotContain("score", "signal", "scam", "fraud", "mule", "risk");
        assertThat(holds.scores.get(id)).isEqualTo(100);
        // The limit was reserved before the hold and is neither released nor sent while it lasts.
        assertThat(downstream.calls).contains("reserveLimit").doesNotContain("releaseLimit", "authorise", "submitToHub");

        holds.decide(id, "RELEASED");
        assertThat(finished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).contains("authorise", "submitToHub");
    }

    /** #716, D-155: after the call the customer has two hours, not five minutes, and is told once that a payment waits. */
    @Test
    void aPaymentLetGoOnAfterTheCallWaitsTwoHoursForItsCustomer() throws Exception {
        fraud.risk = new FraudGateway.Risk(95, true, List.of("MULE_LISTED"));
        String id = start("k-after-call", 100_000);
        awaitHeld(id);
        assertThat(downstream.alerts).isEmpty();
        Instant released = Instant.now();
        holds.decide(id, "RELEASED");
        long until = System.currentTimeMillis() + 20_000;
        while (!"PENDING_AUTH".equals(downstream.statusOf(id, "none")) && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }

        JsonNode row = json.readTree(mvc.perform(get("/process/v1/payments/held").with(meiLing())).andExpect(openApi().isValid(SPEC))
                .andReturn().getResponse().getContentAsString()).at("/toConfirm/0");
        assertThat(row.get("paymentId").asString()).isEqualTo(id);
        assertThat(row.get("payeeId").asString()).isEqualTo(PAYEE);
        assertThat(Instant.parse(row.get("confirmBy").asString())).isBetween(released.plusSeconds(7_190), Instant.now().plusSeconds(7_201));
        assertThat(row.toString().toLowerCase()).doesNotContain("hold", "call", "score", "scam", "fraud", "release");
        assertThat(downstream.alerts).singleElement().satisfies(a -> assertThat(a.message())
                .isEqualTo("Your payment is waiting. Open the app to confirm it's you."));
        assertThat(downstream.pinned).containsKey(id);

        confirm(id);
        assertThat(finished(id).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.hubSubmissions).containsEntry(id, 1);
    }

    /** The app hands over the customer's proof; until the process waits for it the answer is 409, and the app asks again. */
    private void confirm(String id) throws Exception {
        long until = System.currentTimeMillis() + 20_000;
        int status;
        do {
            Thread.sleep(50);
            status = mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(meiLing()).header("Idempotency-Key", "t-" + id)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn().getResponse().getStatus();
        } while (status == 409 && System.currentTimeMillis() < until);
        assertThat(status).isEqualTo(202);
    }

    /** A record closed while the payment waited for its customer stops it after the call as well. */
    @Test
    void aCustomerSuspendedWhileThePaymentWaitsAfterTheCallIsNotSent() throws Exception {
        fraud.risk = new FraudGateway.Risk(95, true, List.of("MULE_LISTED"));
        String id = start("k-after-call-suspended", 100_000);
        awaitHeld(id);
        holds.decide(id, "RELEASED");
        long until = System.currentTimeMillis() + 20_000;
        while (!"PENDING_AUTH".equals(downstream.statusOf(id, "none")) && System.currentTimeMillis() < until) {
            Thread.sleep(50);
        }
        downstream.forcePartySuspended = true;
        confirm(id);
        assertThat(finished(id).get("status").asString()).isEqualTo("REJECTED");
        assertThat(downstream.calls).contains("releaseLimit").doesNotContain("authorise", "submitToHub");
    }

    @Test
    void SCAM_304_anOperatorCancelRejectsThePaymentWithNeutralWording() throws Exception {
        fraud.risk = new FraudGateway.Risk(95, true, List.of("MULE_LISTED"));
        String id = start("k-cancel", 50_000);
        awaitHeld(id);

        holds.decide(id, "CANCELLED");
        JsonNode done = finished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("HOLD_CANCELLED");
        assertThat(done.get("reasonMessage").asString().toLowerCase()).doesNotContain("scam", "fraud", "risk");
        assertThat(done.has("hold")).isFalse();
        assertThat(downstream.calls).doesNotContain("authorise", "submitToHub");
    }

    @Test
    void SCAM_304_aHoldThatRunsOutRejectsThePayment() throws Exception {
        fraud.risk = new FraudGateway.Risk(95, true, List.of("MULE_LISTED"));
        holds.expireOnNextSettle = true;
        JsonNode done = finished(start("k-expire", 50_000));
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("HOLD_CANCELLED");
        assertThat(downstream.calls).doesNotContain("authorise", "submitToHub");
    }

    private String startBody(String key, String body) throws Exception {
        MvcResult accepted = processes.track(mvc.perform(post("/process/v1/payments").with(meiLing()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
    }

    private static String toProxy(String extra) {
        return "{\"paymentType\":\"SG_P2P\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYNOW_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY
                + "\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\"" + extra
                + ",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":2500}}";
    }

    /** #717: a PayNow payee is scored by its kind and value; a high score holds it for a call, release sends it once. */
    @Test
    void SCAM_717_aPayNowPaymentIsHeldForACallThenReleasedAndSentOnce() throws Exception {
        fraud.risk = new FraudGateway.Risk(95, true, List.of("MULE_LISTED"));
        String id = startBody("k-paynow-hold", toProxy(""));
        awaitHeld(id);
        assertThat(fraud.payees).containsExactly("MOBILE|+6591234567");
        assertThat(downstream.calls).contains("reserveLimit").doesNotContain("authorise", "submitToHub");

        holds.decide(id, "RELEASED");
        JsonNode done = finished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.hubSubmissionsOf(id)).isEqualTo(1);
        assertThat(done.toString()).doesNotContain("+6591234567");
    }

    @Test
    void SCAM_717_aPayNowPaymentWithAnNricAndALowScoreGoesOn() throws Exception {
        downstream.proxyScheme = "NRIC";
        downstream.proxyValue = "S1234567D";
        JsonNode done = finished(startBody("k-paynow-nric", toProxy("")));
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(fraud.payees).containsExactly("NRIC|S1234567D");
        assertThat(holds.holds).isEmpty();
    }

    /** The customer enters the code once the payment asks for it. */
    private void confirm(String id) throws Exception {
        long until = System.currentTimeMillis() + 30_000;
        int status = 0;
        while (status != 202 && System.currentTimeMillis() < until) {
            status = mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(meiLing()).header("Idempotency-Key", "t-" + id)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn().getResponse().getStatus();
            if (status != 202) {
                Thread.sleep(200);
            }
        }
        assertThat(status).isEqualTo(202);
    }

    @Test
    void SCAM_717_aScannedQrPaymentGoesOnScoredByItsPayee() throws Exception {
        downstream.proxyScheme = "UEN";
        downstream.proxyValue = "201912345K";
        String id = startBody("k-qr", toProxy(",\"qrPayload\":\"00020101021226370009SG.PAYNOW010120210201912345K6304ABCD\""));
        confirm(id); // a scanned QR is a new payee each time
        JsonNode done = finished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(fraud.payees).containsExactly("UEN|201912345K");
    }

    @Test
    void SCAM_717_aBillPaymentGoesOnScoredByItsBillerCode() throws Exception {
        String body = "{\"paymentType\":\"SG_BILL\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"billerCode\":\"SP-SERVICES\",\"billReference\":\"8812345678\","
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":4500}}";
        String id = startBody("k-bill", body);
        // A bill is not in the step-up rules, so it asks the customer to confirm once scoring has let it through.
        confirm(id);
        JsonNode done = finished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(fraud.payees).containsExactly("BILLER|SP-SERVICES");
        assertThat(fraud.payees.toString()).doesNotContain("8812345678");
    }

    /** Elevated payee risk (60) and nothing else is 20 points: under the warn cut-off, so no hold and no extra step. */
    @Test
    void SCAM_304_anElevatedButNotHighRiskPaymentIsNotHeld() throws Exception {
        fraud.risk = new FraudGateway.Risk(60, false, List.of("REPORTED_BY_OTHER_BANKS"));
        assertThat(finished(start("k-mid", 50_000)).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(holds.holds).isEmpty();
    }
}
