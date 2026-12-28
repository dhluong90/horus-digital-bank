package com.horus.bap.paymentprocess;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.util.Map;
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
 * #291: Satish Kumar (C-1001) pays S$120.00 from Everyday to Lim Mei Ling's account 0123456789 at DBS ({@code SG_FAST_ACCOUNT}).
 * The same {@code payment-order} process runs as for an internal transfer, with the real engines on PostgreSQL and payments
 * and its simulated hub stood in by {@link FakeDownstreams}: the bank code and account format are checked, the order is
 * submitted to the hub once, and the case follows the hub's answer. The type is configuration only (application.yml).
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S",
        "payment-process.hub-wait.pending-tick=PT1S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class OtherBankPaymentFlowTest {

    @Autowired
    org.springframework.jdbc.core.simple.JdbcClient jdbc;

    /** Every table of the process schema, as text, that mentions the marker. */
    private java.util.List<String> tablesHolding(String marker) {
        java.util.List<String> hits = new java.util.ArrayList<>();
        for (String t : jdbc.sql("select table_name from information_schema.tables where table_schema = 'payment_process' "
                + "and table_type = 'BASE TABLE'").query(String.class).list()) {
            long n = jdbc.sql("select count(*) from payment_process.\"" + t + "\" x where x::text like :m").param("m", "%" + marker + "%")
                    .query(Long.class).single();
            if (n > 0) {
                hits.add(t);
            }
        }
        return hits;
    }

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

    /** The fake payments service, also keeping the order each payment asked for. */
    static final class RecordingDownstreams extends FakeDownstreams {
        final Map<String, OrdersV2Gateway.NewOrder> created = new ConcurrentHashMap<>();
        /** When set, payments refuses a proxy or QR order with this code, as the real gateway answers a 422 (the order does not exist). */
        volatile String refuseCreateWith;

        @Override
        public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
            created.putIfAbsent(o.paymentId(), o);
            if (refuseCreateWith != null && o.proxyLookupId() != null) {
                calls.add("createOrderRefused");
                return new OrdersV2Gateway.Order(o.paymentId(), "REFUSED", false, null, null, refuseCreateWith, refuseCreateWith, null, null);
            }
            return super.create(tenantId, key, o);
        }
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        RecordingDownstreams fakeDownstreams() {
            return new RecordingDownstreams();
        }

        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use the jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired RecordingDownstreams downstream;
    @Autowired ObjectMapper json;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;

    private PaymentProcessDrain processes;

    @BeforeEach
    void reset() {
        downstream.reset();
        downstream.created.clear();
        downstream.refuseCreateWith = null;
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
                new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String toDbs(long minor, String bankCode, String accountNumber) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":\"" + accountNumber + "\",\"bankCode\":\"" + bankCode
                + "\",\"name\":\"Lim Mei Ling\"},\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor
                + "},\"remittanceInformation\":{\"unstructured\":\"Dinner\"}}";
    }

    private MvcResult start(String key, String body) throws Exception {
        return processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
    }

    private String paymentId(MvcResult accepted) throws Exception {
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
    }

    /** Satish enters the code: a payee he has not saved and confirmed before is asked for it each time (D-122). */
    private void confirm(String id) {
        org.awaitility.Awaitility.await("order " + id + " in PENDING_AUTH").atMost(java.time.Duration.ofSeconds(20))
                .pollInterval(java.time.Duration.ofMillis(100)).until(() -> "PENDING_AUTH".equals(downstream.statusOf(id, "none")));
        org.awaitility.Awaitility.await("token delivered").atMost(java.time.Duration.ofSeconds(10)).pollInterval(java.time.Duration.ofMillis(200))
                .until(() -> mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(satish()).header("Idempotency-Key", "t-" + id)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn()
                        .getResponse().getStatus() == 202);
    }

    private static String notSaved(String body) {
        return body.replace("\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",", "");
    }

    /** Waits for the whole payment-order process to end (see {@link PaymentProcessDrain}), then reads the case. */
    private JsonNode awaitFinished(String paymentId) throws Exception {
        processes.awaitEnded(paymentId);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + paymentId).with(satish())).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void satishPaysAnAccountAtAnotherBankAndTheHubSettlesIt() throws Exception {
        String id = paymentId(start("k-dbs-120", toDbs(12_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("paymentType").asString()).isEqualTo("SG_FAST_ACCOUNT");
        assertThat(done.at("/creditorAccount/bankCode").asString()).isEqualTo("DBSSSGSG");
        // A case read shows the typed name and the other bank's account number masked only.
        assertThat(done.at("/creditorAccount/accountNumberMasked").asString()).isEqualTo("***6789");
        assertThat(done.at("/creditorAccount/nameMasked").asString()).isEqualTo("L*** M*** L***");
        assertThat(done.toString()).doesNotContain("0123456789", "Lim Mei Ling");
        assertThat(done.has("creditorAccountId")).isFalse();
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));

        // The order names the other bank's account, and the hub gets it once; the other bank's account is never read here.
        OrdersV2Gateway.NewOrder order = downstream.created.get(id);
        assertThat(order.paymentType()).isEqualTo("SG_FAST_ACCOUNT");
        assertThat(order.creditorAccountNumber()).isEqualTo("0123456789");
        assertThat(order.creditorBankCode()).isEqualTo("DBSSSGSG");
        assertThat(order.creditorName()).isEqualTo("Lim Mei Ling");
        assertThat(order.amount().minorUnits()).isEqualTo(12_000);
        assertThat(downstream.calls).containsSubsequence("createOrder", "fastParticipant", "validateOrder", "reserveLimit",
                "authorise", "submitToHub", "sendAlert").containsOnlyOnce("submitToHub", "fastParticipant", "accountFacts")
                .doesNotContain("releaseLimit", "rejectOrder");
    }

    /** #309 D5: the limit step names the payment type, so payments counts and caps a pay-anyone payment as SG_FAST, not as an internal transfer. */
    @Test
    void aPayAnyonePaymentIsReservedAsSgFastAndRefusedByTheCustomerLimit() throws Exception {
        // Given Satish's own SG_FAST limit is S$30.00 (payments enforces it by limit type)
        downstream.limitCaps.put("SG_FAST", com.horus.bap.commons.money.Money.ofMinor("SGD", 3_000));
        // When he pays S$41.00 to an account at DBS
        String id = paymentId(start("k-fast-own-limit", toDbs(4_100, "DBSSSGSG", "0123456789")));
        JsonNode done = awaitFinished(id);
        // Then the reservation names SG_FAST and the payment is refused, nothing submitted to the hub
        assertThat(downstream.limitTypes).containsExactly("SG_FAST");
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(downstream.calls).doesNotContain("submitToHub");
    }

    /** #309 (security review): the limit step passes the segment from the customer record, so a segment row can match. */
    @Test
    void theCustomersSegmentFromTheCustomerRecordSelectsTheLimitRow() throws Exception {
        // Given Satish is PRESTIGE on the customer record, then RETAIL
        String prestige = paymentId(start("k-seg-prestige", toDbs(4_100, "DBSSSGSG", "0123456789")));
        assertThat(awaitFinished(prestige).at("/limitDecision/ruleId").asString()).isEqualTo("LIM-FAST-PRESTIGE");
        downstream.segment = "RETAIL";
        String retail = paymentId(start("k-seg-retail", toDbs(4_100, "DBSSSGSG", "0123456789")));
        assertThat(awaitFinished(retail).at("/limitDecision/ruleId").asString()).isEqualTo("LIM-FAST-RETAIL");
        // And a customer record with no segment falls to the retail row, never to a higher one
        downstream.segment = "";
        String none = paymentId(start("k-seg-none", toDbs(4_100, "DBSSSGSG", "0123456789")));
        assertThat(awaitFinished(none).at("/limitDecision/ruleId").asString()).isEqualTo("LIM-FAST-RETAIL");
    }

    @Test
    void aPayAnyonePaymentIsRefusedByTheBankCapOfSgFast() throws Exception {
        // Given the bank's approved SG_FAST cap is S$100.00 a day
        downstream.limitCaps.put("SG_FAST", com.horus.bap.commons.money.Money.ofMinor("SGD", 10_000));
        // When Satish pays S$250.00 to DBS, the cap refuses; S$80.00 goes through
        String over = paymentId(start("k-fast-cap-over", toDbs(25_000, "DBSSSGSG", "0123456789")));
        assertThat(awaitFinished(over).get("status").asString()).isEqualTo("REJECTED");
        String within = paymentId(start("k-fast-cap-ok", toDbs(8_000, "DBSSSGSG", "0123456789")));
        assertThat(awaitFinished(within).get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.limitTypes).containsOnly("SG_FAST");
    }

    @Test
    void aSavedPayeeIdReachesThePaymentsOrderSoTheFirstPaymentRuleCanApply() throws Exception {
        String body = toDbs(12_000, "DBSSSGSG", "0123456789");
        String id = paymentId(start("k-dbs-payee", body));
        awaitFinished(id);
        assertThat(downstream.created.get(id).payeeId()).isEqualTo(FakeDownstreams.SAVED_PAYEE);
        String plain = paymentId(start("k-dbs-nopayee", notSaved(toDbs(12_000, "DBSSSGSG", "0123456789"))));
        confirm(plain);
        awaitFinished(plain);
        assertThat(downstream.created.get(plain).payeeId()).isNull();
    }

    private static String toProxy(long minor, String qrPayload) {
        return "{\"paymentType\":\"SG_P2P\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYNOW_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\","
                + (qrPayload == null ? "" : "\"qrPayload\":\"" + qrPayload + "\",")
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + minor + "},\"remittanceInformation\":{\"unstructured\":\"Lunch\"}}";
    }

    /** #437: Satish pays a PayNow mobile number he checked, and a scanned SGQR. Payments gets the lookup (and the payload), never an account. */
    @Test
    void satishPaysAPayNowProxyAndAScannedQrByTheirLookups() throws Exception {
        String qr = "00020101021226370009SG.PAYNOW0101021320191234K5802SG5909ROHAN SHOP6304ABCD";
        String proxyId = paymentId(start("k-proxy", toProxy(2_500, null)));
        JsonNode proxyDone = awaitFinished(proxyId);
        assertThat(proxyDone.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(proxyDone.get("paymentType").asString()).isEqualTo("SG_P2P");
        OrdersV2Gateway.NewOrder proxyOrder = downstream.created.get(proxyId);
        assertThat(proxyOrder.proxyLookupId()).isEqualTo("pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB");
        assertThat(proxyOrder.qrPayload()).isNull();
        assertThat(proxyOrder.payeeId()).isEqualTo(FakeDownstreams.SAVED_PAYNOW_PAYEE);
        assertThat(proxyOrder.creditorAccountNumber()).isNull();

        String qrId = paymentId(start("k-qr", toProxy(1_250, qr)));
        confirm(qrId); // a QR code is a new payee each time, even when the request names a saved one
        JsonNode qrDone = awaitFinished(qrId);
        assertThat(downstream.created.get(qrId).payeeId()).isNull();
        assertThat(qrDone.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.created.get(qrId).qrPayload()).isEqualTo(qr);
        assertThat(qrDone.toString()).doesNotContain("ROHAN SHOP", qr);
        assertThat(downstream.created.get(qrId).toString()).doesNotContain("ROHAN SHOP");
        // An (#440): the payload is in no table of the schema (case, engine variables, jobs, history, vault) once payments has answered.
        assertThat(tablesHolding("ROHAN SHOP")).isEmpty();
        assertThat(tablesHolding("SG.PAYNOW0101021320191234")).isEmpty();
        assertThat(downstream.calls).contains("confirmProxyLookup");
        // The same key replays the same payment.
        MvcResult replay = start("k-qr", toProxy(1_250, qr));
        assertThat(json.readTree(replay.getResponse().getContentAsString()).get("paymentId").asString()).isEqualTo(qrId);
        assertThat(replay.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
    }

    /**
     * #340: SG_FAMILY_ALLOWANCE exists only as configuration (profile, payment-types, pay-limits row): Satish sends his mother's PayNow
     * number S$300.00 and the same payment-order process pays it, counted in its own limit bucket under its own row.
     */
    @Test
    void satishPaysAFamilyAllowanceTypeThatIsOnlyConfiguration() throws Exception {
        String body = toProxy(30_000, null).replace("SG_P2P", "SG_FAMILY_ALLOWANCE");
        String id = paymentId(start("k-family", body));
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("paymentType").asString()).isEqualTo("SG_FAMILY_ALLOWANCE");
        assertThat(done.at("/limitDecision/ruleId").asString()).isEqualTo("LIM-FAMILY-ALLOWANCE");
        assertThat(downstream.limitTypes).containsExactly("SG_FAMILY_ALLOWANCE");
        OrdersV2Gateway.NewOrder order = downstream.created.get(id);
        assertThat(order.paymentType()).isEqualTo("SG_FAMILY_ALLOWANCE");
        assertThat(order.proxyLookupId()).isEqualTo("pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB");
        assertThat(order.creditorAccountNumber()).isNull();
        assertThat(downstream.calls).containsSubsequence("createOrder", "reserveLimit", "authorise", "submitToHub", "sendAlert");
        // A type the bank has not configured is refused at the door.
        MvcResult unknown = start("k-family-unknown", toProxy(30_000, null).replace("SG_P2P", "SG_FAMILY_BONUS"));
        assertThat(unknown.getResponse().getStatus()).isEqualTo(422);
        assertThat(unknown.getResponse().getContentAsString()).contains("PAYMENT_TYPE_INACTIVE");
    }

    /**
     * #564: one family allowance payment of S$600 is over the S$500 per-payment limit of its pay-limits row although the day total (S$600
     * of S$2,000) is far from the daily limit. It ends rejected with its own code, and nothing is reserved or sent. S$400 is paid.
     */
    @Test
    void aFamilyAllowanceOverThePerPaymentLimitIsRefusedAndOneWithinItIsPaid() throws Exception {
        String over = paymentId(start("k-family-600", toProxy(60_000, null).replace("SG_P2P", "SG_FAMILY_ALLOWANCE")));
        JsonNode refused = awaitFinished(over);
        assertThat(refused.get("status").asString()).isEqualTo("REJECTED");
        assertThat(refused.get("reasonCode").asString()).isEqualTo("PER_PAYMENT_LIMIT_EXCEEDED");
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");

        String within = paymentId(start("k-family-400", toProxy(40_000, null).replace("SG_P2P", "SG_FAMILY_ALLOWANCE")));
        assertThat(awaitFinished(within).get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void aQrOrderPaymentsRefusesEndsRejectedWithItsCodeAndNothingIsHeld() throws Exception {
        downstream.refuseCreateWith = "QR_AMOUNT_MISMATCH";
        String id = paymentId(start("k-qr-mismatch", toProxy(900, "00020101021226370009SG.PAYNOW5909ROHAN SHOP6304ABCD")));
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("QR_AMOUNT_MISMATCH");
        assertThat(downstream.calls).contains("createOrderRefused").doesNotContain("reserveLimit", "rejectOrder", "submitToHub");
        assertThat(tablesHolding("ROHAN SHOP")).isEmpty();
    }

    @Test
    void aRejectAtTheOtherBankEndsRejectedWithTheHubReasonAndReleasesTheLimit() throws Exception {
        downstream.hub = FakeDownstreams.Hub.REJECT_AC04;
        String id = paymentId(start("k-dbs-ac04", toDbs(12_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("AC04");
        assertThat(downstream.calls).containsSubsequence("reserveLimit", "authorise", "submitToHub", "releaseLimit", "sendAlert")
                .containsOnlyOnce("submitToHub");
    }

    /** #632: the hub's own limit refused, so the figures of the payment type, stored when the rules allowed it, do not explain it. */
    @Test
    void aRefusalByTheHubsOwnLimitGivesNoFigure() throws Exception {
        downstream.hub = FakeDownstreams.Hub.REJECT_AM14;
        String id = paymentId(start("k-dbs-am14", toDbs(21_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(done.at("/limitDecision/outcome").asString()).isEqualTo("ALLOW");
        assertThat(done.has("limit")).isFalse();
        assertThat(downstream.calls).containsSubsequence("reserveLimit", "submitToHub", "releaseLimit");
    }

    @Test
    void aLostHubAnswerIsRecoveredByAStatusQueryNeverByASecondSubmission() throws Exception {
        downstream.hub = FakeDownstreams.Hub.LOST_STATUS;
        String id = paymentId(start("k-dbs-lost", toDbs(12_000, "DBSSSGSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.calls).containsSubsequence("submitToHub", "hubQuery", "sendAlert").containsOnlyOnce("submitToHub");
        assertThat(downstream.hubSubmissionsOf(id)).as("hub submissions of %s", id).isEqualTo(1);
    }

    @Test
    void aBankThatIsNotAFastParticipantIsRejectedBeforeTheHub() throws Exception {
        String id = paymentId(start("k-unknown-bank", toDbs(12_000, "NOSUCHSG", "0123456789")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("BANK_CODE_INVALID");
        assertThat(downstream.calls).contains("rejectOrder").doesNotContain("reserveLimit", "submitToHub");
    }

    @Test
    void theSameKeyReturnsTheSameAnswerAndCreatesOneOrder() throws Exception {
        MvcResult first = start("k-dbs-replay", toDbs(12_000, "DBSSSGSG", "0123456789"));
        MvcResult second = start("k-dbs-replay", toDbs(12_000, "DBSSSGSG", "0123456789"));
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(second.getResponse().getContentAsString()).isEqualTo(first.getResponse().getContentAsString());
        awaitFinished(paymentId(first));
        assertThat(downstream.calls.stream().filter("createOrder"::equals).count()).isEqualTo(1);

        // The same key for another account at the other bank is a different request.
        assertThat(start("k-dbs-replay", toDbs(12_000, "DBSSSGSG", "0123456780")).getResponse().getStatus()).isEqualTo(422);
    }

    /** #450: the number the own-bank name check accepted (100-300001-5) is accepted on pay and completes. */
    @Test
    void satishPaysAnOwnBankAccountNumberTheNameCheckAccepted() throws Exception {
        downstream.payeeAccounts.put(FakeDownstreams.SAVED_PAYEE, java.util.List.of("100-300001-5", "HORUSSGSG"));
        String id = paymentId(start("k-own-bank-450", toDbs(5_000, "HORUSSGSG", "100-300001-5")));

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.at("/creditorAccount/bankCode").asString()).isEqualTo("HORUSSGSG");
    }

    private static String toRohan(String name, String payeeId) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + (payeeId == null ? "" : "\"payeeId\":\"" + payeeId + "\",")
                + "\"creditorAccount\":{\"accountNumber\":\"100-300001-5\",\"bankCode\":\"HORUSSGSG\",\"name\":\"" + name
                + "\"},\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":2500}}";
    }

    /** #744: the app only has the masked name; screening and the order get the full one, the answers never do. */
    @Test
    void aCustomerOfThisBankIsPaidWithTheFullNameOfTheNameCheckAndTheAppSeesItMasked() throws Exception {
        MvcResult accepted = start("k-own-744", toRohan("Rohan N***", null));
        String id = paymentId(accepted);
        confirm(id);
        JsonNode done = awaitFinished(id);

        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(downstream.screened).containsOnly("Rohan Nair");
        assertThat(downstream.created.get(id).creditorName()).isEqualTo("Rohan Nair");
        assertThat(downstream.ownBankNameReads).containsExactly("bank-a/C-1001/100-300001-5/null");
        assertThat(accepted.getResponse().getContentAsString() + done).doesNotContain("Rohan Nair");
        // the same request again, even with another text for the name, is the same payment
        MvcResult again = start("k-own-744", toRohan("Mallory", null));
        assertThat(again.getResponse().getStatus()).isEqualTo(200);
        assertThat(again.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(again.getResponse().getContentAsString()).isEqualTo(accepted.getResponse().getContentAsString());
    }

    @Test
    void aSavedPayeeOfThisBankIsReadAsKnownAndAnotherCustomersPayeeIsNot() throws Exception {
        downstream.payeeAccounts.put("pye_01JD0000000000000000000001", java.util.List.of("100-300001-5", "HORUSSGSG"));
        awaitFinished(paymentId(start("k-own-saved", toRohan("Rohan N***", "pye_01JD0000000000000000000001"))));
        downstream.payeeOwners.put("pye_01JD0000000000000000000002", "C-2002");
        downstream.ownBankName = new com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.OwnBankName(null, "NAME_CHECK_REQUIRED");
        MvcResult refused = start("k-own-foreign", toRohan("Rohan N***", "pye_01JD0000000000000000000002"));

        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        assertThat(refused.getResponse().getContentAsString()).contains("NAME_CHECK_REQUIRED").doesNotContain("Rohan");
        assertThat(downstream.ownBankNameReads).containsExactly("bank-a/C-1001/100-300001-5/SAVED_PAYEE", "bank-a/C-1001/100-300001-5/null");
    }

    @Test
    void aNameThatCannotBeReadNowStartsNothingAndTheSameKeyWorksLater() throws Exception {
        downstream.ownBankNameDown = true;
        MvcResult down = start("k-own-down", toRohan("Rohan N***", null));
        assertThat(down.getResponse().getStatus()).isEqualTo(503);
        assertThat(down.getResponse().getContentAsString()).contains("NAME_CHECK_UNAVAILABLE").doesNotContain("Rohan");
        assertThat(downstream.created).isEmpty();

        downstream.ownBankNameDown = false;
        String id = paymentId(start("k-own-down", toRohan("Rohan N***", null)));
        confirm(id);
        assertThat(awaitFinished(id).get("status").asString()).isEqualTo("COMPLETED");
    }

    @Test
    void anOtherBankPaymentWithoutTheAccountIsRefused() throws Exception {
        String noCreditor = "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccountId\":\"" + FakeDownstreams.SAVINGS + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":12000}}";
        mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-no-creditor")
                        .contentType(MediaType.APPLICATION_JSON).content(noCreditor))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(openApi().isValid(SPEC));
    }

    @Test
    void aTypeThatIsNotConfiguredIsInactive() throws Exception {
        String p2p = toDbs(12_000, "DBSSSGSG", "0123456789").replace("SG_FAST_ACCOUNT", "SG_UNKNOWN");
        MvcResult r = mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", "k-p2p")
                        .contentType(MediaType.APPLICATION_JSON).content(p2p))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PAYMENT_TYPE_INACTIVE")).andReturn();
        // The refusal does not echo what the caller sent as the type.
        assertThat(r.getResponse().getContentAsString()).doesNotContain("SG_UNKNOWN");
    }

    private static String toDbs(String accountNumber, String bankCode, String name, String remittance, String endToEndId) {
        return "{\"paymentType\":\"SG_FAST_ACCOUNT\",\"payeeId\":\"" + FakeDownstreams.SAVED_PAYEE + "\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"accountNumber\":" + json(accountNumber) + ",\"bankCode\":" + json(bankCode)
                + ",\"name\":" + json(name) + "},\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":12000},"
                + "\"remittanceInformation\":{\"unstructured\":" + json(remittance) + "}"
                + (endToEndId == null ? "" : ",\"endToEndId\":" + json(endToEndId)) + "}";
    }

    private static String json(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') {
                sb.append('\\').append(ch);
            } else if (ch < 0x20) {
                sb.append(String.format("\\u%04x", (int) ch));
            } else {
                sb.append(ch);
            }
        }
        return sb.append('"').toString();
    }

    private void assertRefused(String key, String body, String field) throws Exception {
        MvcResult r = mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.violations[0].field").value("creditorAccount." + field)).andReturn();
        assertThat(r.getResponse().getContentAsString()).doesNotContain("Mallory");
    }

    @Test
    void theTypedAccountIsBoundedAndHasNoControlCharactersBeforeAnythingIsStored() throws Exception {
        String name141 = "Lim Mei Ling " + "a".repeat(128);
        assertRefused("k-name-141", toDbs("0123456789", "DBSSSGSG", name141, "Dinner", null), "name");
        assertRefused("k-name-lf", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling\nMallory", "Dinner", null), "name");
        assertRefused("k-name-cr", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling\r", "Dinner", null), "name");
        assertRefused("k-name-tab", toDbs("0123456789", "DBSSSGSG", "Lim\tMei Ling", "Dinner", null), "name");
        assertRefused("k-name-blank", toDbs("0123456789", "DBSSSGSG", "   ", "Dinner", null), "name");
        assertRefused("k-acct-35", toDbs("1".repeat(35), "DBSSSGSG", "Lim Mei Ling", "Dinner", null), "accountNumber");
        assertRefused("k-acct-double-dash", toDbs("012--345678", "DBSSSGSG", "Lim Mei Ling", "Dinner", null), "accountNumber");
        assertRefused("k-bank-12", toDbs("0123456789", "DBSSSGSGXXXX", "Lim Mei Ling", "Dinner", null), "bankCode");
        assertRefused("k-bank-lf", toDbs("0123456789", "DBSS\nSGSG", "Lim Mei Ling", "Dinner", null), "bankCode");
        assertThat(downstream.calls).doesNotContain("createOrder");

        // At the limits it is accepted: a 140-character name, a 34-character account and an 11-character bank code.
        String name140 = "Lim Mei Ling " + "a".repeat(127);
        MvcResult ok = start("k-at-limits", toDbs("1".repeat(34), "DBSSSGSGXXX", "  " + name140 + "  ", "Dinner", null));
        assertThat(ok.getResponse().getStatus()).isEqualTo(202);
    }

    @Test
    void aSeparatorInsideAFieldDoesNotMakeTwoRequestsLookTheSame() throws Exception {
        // Joined with "|", both bodies would read "...|Dinner|E2E|X|...". The second is a different request.
        MvcResult first = start("k-fingerprint", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling", "Dinner|E2E", "X"));
        assertThat(first.getResponse().getStatus()).isEqualTo(202);
        assertThat(start("k-fingerprint", toDbs("0123456789", "DBSSSGSG", "Lim Mei Ling", "Dinner", "E2E|X")).getResponse().getStatus())
                .isEqualTo(422);
        // Spaces around the typed name are removed before the fingerprint, as before storing: this is the same request.
        assertThat(start("k-fingerprint", toDbs("0123456789", "DBSSSGSG", " Lim Mei Ling ", "Dinner|E2E", "X")).getResponse().getStatus())
                .isEqualTo(200);
    }
}
