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
 * M6 (#334, #335): Satish Kumar (C-1001) sends USD 1,000.00 to Jane Smith at Chase in the United States ({@code SG_SWIFT_OUT}, firm
 * quote, purpose family support) and S$500.00 to Anand Kumar's UPI address in India ({@code SG_XB_PAYNOW}). The same {@code payment-order}
 * process runs; the beneficiary is screened by name, bank and country although there is no creditor account id, and payments gets
 * the creditor as the customer typed it.
 */
@SpringBootTest(properties = {"payment-process.downstream.payments-url=http://unused", "payment-process.downstream.ledger-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=100ms", "payment-process.hub-wait.status-timeout=PT1S",
        "payment-process.hub-wait.max-queries=1", "payment-process.hub-wait.tick=PT1S",
        "payment-process.hub-wait.pending-tick=PT1S"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
class OverseasPaymentFlowTest {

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
        /** The limit each reservation was made against, by limit type: the value the pay-limits rule set read from configuration. */
        final Map<String, com.horus.bap.commons.money.Money> limitsSeen = new ConcurrentHashMap<>();

        @Override
        public synchronized Reservation reserveLimit(String tenantId, String key, String partyId, String limitType, String paymentId,
                                                     com.horus.bap.commons.money.Money amount, com.horus.bap.commons.money.Money limit,
                                                     String channel) {
            limitsSeen.put(limitType, limit);
            if (limit != null && amount.minorUnits() > limit.minorUnits()) {
                calls.add("reserveLimit");
                limitTypes.add(limitType);
                return new Exceeded("LIMIT_EXCEEDED", "Over the limit for " + limitType);
            }
            return super.reserveLimit(tenantId, key, partyId, limitType, paymentId, amount, limit, channel);
        }

        @Override
        public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
            created.putIfAbsent(o.paymentId(), o);
            if (refuseCreateWith != null && (o.proxyLookupId() != null || o.overseas() != null)) {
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
        downstream.limitsSeen.clear();
        processes = new PaymentProcessDrain(cases, engine, json);
    }

    /** No payment of this test may still be running, and calling the shared fakes, when the next test starts. */
    @AfterEach
    void drain() {
        processes.drain();
    }

    static RequestPostProcessor satish() {
        return ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"), new SimpleGrantedAuthority("SCOPE_svc:payment.step-up"),
                new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private static String swift(long debitMinor, String name, String country) {
        return "{\"paymentType\":\"SG_SWIFT_OUT\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"" + country + "\",\"beneficiary\":{\"name\":\"" + name
                + "\",\"accountNumber\":\"123456789012\"},\"bank\":{\"bic\":\"CHASUS33\",\"name\":\"JPMorgan Chase\"},"
                + "\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFB\",\"creditAmount\":{\"currency\":\"USD\",\"amountMinor\":100000},"
                + "\"chargeBearer\":\"SHA\",\"purposeCode\":\"FAMT\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + debitMinor + "},"
                + "\"remittanceInformation\":{\"unstructured\":\"Family support\"}}";
    }

    private static String paynowIndia(long debitMinor) {
        return "{\"paymentType\":\"SG_XB_PAYNOW\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"IN\",\"beneficiary\":{\"name\":\"Anand Kumar\","
                + "\"proxy\":{\"method\":\"VPA\",\"value\":\"anand@okbank\"}},\"bank\":{\"name\":\"State Bank of India\"},"
                + "\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFC\",\"creditAmount\":{\"currency\":\"INR\",\"amountMinor\":3100000},"
                + "\"chargeBearer\":\"SHA\",\"purposeCode\":\"FAMT\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + debitMinor + "}}";
    }

    /** The body of the app for a PayNow link abroad (#744): the name check and no name. */
    private static String paynowLinkIndia() {
        return "{\"paymentType\":\"SG_XB_PAYNOW\",\"debtorAccountId\":\"" + FakeDownstreams.EVERYDAY + "\","
                + "\"creditorAccount\":{\"kind\":\"OVERSEAS\",\"country\":\"IN\",\"beneficiary\":{\"proxy\":{\"method\":\"XB_PROXY\",\"value\":\"+919876543210\"}},"
                + "\"quoteId\":\"fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFD\",\"creditAmount\":{\"currency\":\"INR\",\"amountMinor\":637200},"
                + "\"chargeBearer\":\"SHA\",\"purposeCode\":\"FAMT\",\"proxyLookupId\":\"pxl_01JZ9K3Q7M8T3V5R4N6P2B1CFB\"},"
                + "\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":10250}}";
    }

    @Test
    void aPayNowLinkAbroadTakesTheFullNameFromItsNameCheckAndShowsItMasked() throws Exception {
        downstream.proxyScheme = "XB_PROXY";
        downstream.proxyValue = "+919876543210";
        downstream.proxyRegisteredName = "Rohan Kapoor";
        MvcResult accepted = start("k-in-744", paynowLinkIndia());
        String id = paymentId(accepted);
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(20)).until(() -> !downstream.screened.isEmpty());

        assertThat(downstream.screened).containsOnly("Rohan Kapoor");
        assertThat(cases.find("bank-a", id)).isPresent();
        String seen = mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString();
        assertThat(accepted.getResponse().getContentAsString() + seen).doesNotContain("Rohan Kapoor");
    }

    @Test
    void aPayNowLinkAbroadWithTheNameCheckOfAnotherCustomerIsRefused() throws Exception {
        downstream.proxyValue = "+919876543210";
        downstream.proxyLookupParty = "C-2002";
        MvcResult refused = start("k-in-foreign", paynowLinkIndia());
        assertThat(refused.getResponse().getStatus()).isEqualTo(422);
        assertThat(refused.getResponse().getContentAsString()).contains("PROXY_LOOKUP_MISMATCH");
        assertThat(downstream.created).isEmpty();
    }

    private MvcResult start(String key, String body) throws Exception {
        return processes.track(mvc.perform(post("/process/v1/payments").with(satish()).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn());
    }

    private String paymentId(MvcResult accepted) throws Exception {
        assertThat(accepted.getResponse().getStatus()).isEqualTo(202);
        return json.readTree(accepted.getResponse().getContentAsString()).get("paymentId").asString();
    }

    /** An overseas type is not listed in pay-step-up, so it fails closed and asks for step-up; Satish confirms with Face ID. */
    private void confirm(String id) {
        org.awaitility.Awaitility.await("order " + id + " in PENDING_AUTH").atMost(java.time.Duration.ofSeconds(20))
                .pollInterval(java.time.Duration.ofMillis(100)).until(() -> downstream.calls.contains("requestAuthorisation"));
        org.awaitility.Awaitility.await("token delivered").atMost(java.time.Duration.ofSeconds(10)).pollInterval(java.time.Duration.ofMillis(200))
                .until(() -> mvc.perform(post("/process/v1/payments/" + id + "/step-up").with(satish()).header("Idempotency-Key", "t-" + id)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"stepUpToken\":\"sut_valid_faceid\"}")).andReturn()
                        .getResponse().getStatus() == 202);
    }

    private JsonNode awaitFinished(String paymentId) throws Exception {
        processes.awaitEnded(paymentId);
        return json.readTree(mvc.perform(get("/process/v1/payments/" + paymentId).with(satish())).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void OVS_334_335_satishSendsUsd1000ToJaneSmithBySwiftAndTheHubSettlesIt() throws Exception {
        String id = paymentId(start("k-swift-usd1000", swift(135_000, "Jane Smith", "US")));
        confirm(id);

        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.get("paymentType").asString()).isEqualTo("SG_SWIFT_OUT");
        // A case read shows the beneficiary masked only
        assertThat(done.at("/overseasCreditor/country").asString()).isEqualTo("US");
        assertThat(done.at("/overseasCreditor/nameMasked").asString()).isEqualTo("J*** S***");
        assertThat(done.at("/overseasCreditor/accountMasked").asString()).isEqualTo("***9012");
        assertThat(done.toString()).doesNotContain("Jane Smith", "123456789012");
        assertThat(done.has("creditorAccount")).isFalse();
        assertThat(done.has("creditorAccountId")).isFalse();
        mvc.perform(get("/process/v1/payments/" + id).with(satish())).andExpect(openApi().isValid(SPEC));

        // payments got the creditor as typed, the route of the type and the quote
        OrdersV2Gateway.NewOrder order = downstream.orders.get(id);
        assertThat(order.route()).isEqualTo("SWIFT");
        assertThat(order.overseas().country()).isEqualTo("US");
        assertThat(order.overseas().beneficiaryName()).isEqualTo("Jane Smith");
        assertThat(order.overseas().quoteId()).isEqualTo("fxq_01JZ9K3Q7M8T3V5R4N6P2B1CFB");
        assertThat(order.overseas().creditAmount().minorUnits()).isEqualTo(100_000);
        assertThat(order.overseas().creditAmount().currency().toString()).isEqualTo("USD");
        assertThat(order.overseas().chargeBearer()).isEqualTo("SHA");
        assertThat(order.overseas().purposeCode()).isEqualTo("FAMT");
        assertThat(order.amount().minorUnits()).isEqualTo(135_000);
        assertThat(downstream.calls).containsSubsequence("createOrder", "validateOrder", "reserveLimit", "authorise", "submitToHub")
                .doesNotContain("fastParticipant", "releaseLimit", "rejectOrder");
        assertThat(downstream.limitTypes).containsExactly("SG_SWIFT_OUT");
        assertThat(downstream.limitsSeen.get("SG_SWIFT_OUT").minorUnits()).as("default S$50,000.00 from configuration").isEqualTo(5_000_000);
    }

    @Test
    void OVS_334_335_theBeneficiaryIsScreenedByNameBankAndCountryWithNoCreditorAccountId() throws Exception {
        String id = paymentId(start("k-swift-screen", swift(135_000, "Jane Smith", "US")));
        confirm(id);
        awaitFinished(id);
        assertThat(downstream.screened).as("name, BIC and bank name are each screened").hasSize(3);
        assertThat(downstream.screened.get(0)).contains("Jane Smith");
        assertThat(String.join(" ", downstream.screened)).contains("CHASUS33").contains("JPMorgan Chase");
    }

    @Test
    void OVS_334_335_aScreeningHitOnTheBeneficiaryStopsThePaymentBeforeAnyMoneyMoves() throws Exception {
        downstream.screeningAnswer = com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus.TRUE_HIT;
        String id = paymentId(start("k-swift-hit", swift(135_000, "Jane Smith", "US")));
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");
    }

    @Test
    void OVS_334_335_satishSendsToIndiaOnPayNowCrossBorderWithinTheDailyTotal() throws Exception {
        String id = paymentId(start("k-xb-india", paynowIndia(50_000)));
        confirm(id);
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(done.at("/overseasCreditor/country").asString()).isEqualTo("IN");
        assertThat(done.toString()).doesNotContain("Anand Kumar", "anand@okbank");
        OrdersV2Gateway.NewOrder order = downstream.orders.get(id);
        assertThat(order.route()).isEqualTo("PAYNOW_XB");
        assertThat(order.overseas().beneficiary().toString()).contains("VPA", "anand@okbank");
        assertThat(downstream.limitTypes).containsExactly("SG_XB_PAYNOW");
        assertThat(downstream.limitsSeen.get("SG_XB_PAYNOW").minorUnits()).as("default S$1,000.00 from configuration").isEqualTo(100_000);
    }

    @Test
    void OVS_334_335_aDebitOverTheConfiguredPayNowCrossBorderTotalIsRefused() throws Exception {
        // the default total is S$1,000.00 a day; S$1,200.00 is over it
        String id = paymentId(start("k-xb-over", paynowIndia(120_000)));
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(downstream.calls).doesNotContain("submitToHub");
    }

    @Test
    void OVS_334_335_aQuoteRefusalShowsTheCustomerAFixedMessageAndNoMoneyMoves() throws Exception {
        downstream.refuseCreateWith = "FX_QUOTE_EXPIRED";
        String id = paymentId(start("k-swift-expired", swift(135_000, "Jane Smith", "US")));
        JsonNode done = awaitFinished(id);
        assertThat(done.get("status").asString()).isEqualTo("REJECTED");
        assertThat(done.get("reasonCode").asString()).isEqualTo("FX_QUOTE_EXPIRED");
        assertThat(done.get("reasonMessage").asString()).isNotBlank();
        assertThat(downstream.calls).doesNotContain("reserveLimit", "submitToHub");
    }

    @Test
    void OVS_334_335_aReplayWithADifferentQuoteIsAKeyReuseMismatchAndTheSameBodyReplaysTheFirstAnswer() throws Exception {
        String first = paymentId(start("k-swift-replay", swift(135_000, "Jane Smith", "US")));
        MvcResult again = start("k-swift-replay", swift(135_000, "Jane Smith", "US"));
        String replay = json.readTree(again.getResponse().getContentAsString()).get("paymentId").asString();
        assertThat(replay).isEqualTo(first);
        confirm(first);
        awaitFinished(first);
        // a different beneficiary name or country under the same key is a different request
        MvcResult other = start("k-swift-replay", swift(135_000, "Jane Smyth", "US"));
        assertThat(other.getResponse().getStatus()).isEqualTo(422);
        MvcResult otherCountry = start("k-swift-replay", swift(135_000, "Jane Smith", "GB"));
        assertThat(otherCountry.getResponse().getStatus()).isEqualTo(422);
    }

    @Test
    void OVS_334_335_anOverseasCreditorOnAnotherTypeAndAMissingOneAreRefused() throws Exception {
        String onFast = swift(135_000, "Jane Smith", "US").replace("SG_SWIFT_OUT", "SG_FAST_ACCOUNT");
        assertThat(start("k-kind-fast", onFast).getResponse().getStatus()).isEqualTo(422);
        String noCountry = swift(135_000, "Jane Smith", "US").replace("\"country\":\"US\",", "");
        assertThat(start("k-no-country", noCountry).getResponse().getStatus()).isEqualTo(422);
        String withAccountId = swift(135_000, "Jane Smith", "US").replace("\"creditorAccount\"", "\"creditorAccountId\":\"100-200002-9\",\"creditorAccount\"");
        assertThat(start("k-both", withAccountId).getResponse().getStatus()).isEqualTo(422);
    }

    static RequestPostProcessor bff() {
        return ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.creditor.read"), new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    private JsonNode creditorRead(String id) throws Exception {
        MvcResult r = mvc.perform(get("/process/v1/payments/" + id + "/creditor").with(bff())).andExpect(openApi().isValid(SPEC)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(200);
        return json.readTree(r.getResponse().getContentAsString());
    }

    @Test
    void OVS_338_theDigestIsMadeOnceAtAcceptAndTheBffReadsItWithTheMaskedViewAndNothingElse() throws Exception {
        String id = paymentId(start("k-digest-1", swift(135_000, "Jane Smith", "US")));
        JsonNode read = creditorRead(id);

        // one read: the digest and the masked view the customer confirms, from the same stored case
        String ref = read.get("creditorRef").asString();
        assertThat(ref).matches("OVERSEAS1:k2:[0-9a-f]{64}");
        assertThat(read.at("/overseasCreditor/nameMasked").asString()).isEqualTo("J*** S***");
        assertThat(read.at("/overseasCreditor/accountMasked").asString()).isEqualTo("***9012");
        assertThat(read.at("/overseasCreditor/country").asString()).isEqualTo("US");
        assertThat(read.at("/overseasCreditor/bank").asString()).isEqualTo("JPMorgan Chase");
        assertThat(read.at("/overseasCreditor/creditAmount/amountMinor").asLong()).isEqualTo(100_000);
        assertThat(read.at("/overseasCreditor/creditAmount/currency").asString()).isEqualTo("USD");
        assertThat(read.toString()).doesNotContain("Jane Smith", "123456789012", "CHASUS33");
        assertThat(read.has("accountNumber")).isFalse();

        // the same digest goes to payments, where it is made again from what payments receives and compared
        confirm(id);
        awaitFinished(id);
        assertThat(downstream.orders.get(id).overseas().creditorRef()).isEqualTo(ref);

        // the digest is the HMAC of the stored creditor under this tenant's key, this payment id and this type
        var key = new com.horus.bap.commons.binding.FileCreditorKeys(java.nio.file.Path.of(
                System.getProperty("payment-process.creditor-binding.keys-file"))).find("bank-a", "k2").orElseThrow();
        assertThat(ref).isEqualTo(com.horus.bap.commons.binding.CreditorBinding.ref(key, "bank-a", id, "SG_SWIFT_OUT",
                downstream.orders.get(id).overseas().boundFields()));
    }

    @Test
    void OVS_338_theDigestIsNeverOnACaseReadAndTheSameBeneficiaryOnTwoPaymentsGivesTwoDigests() throws Exception {
        String one = paymentId(start("k-digest-2a", swift(135_000, "Jane Smith", "US")));
        String two = paymentId(start("k-digest-2b", swift(135_000, "Jane Smith", "US")));
        String refOne = creditorRead(one).get("creditorRef").asString();
        String refTwo = creditorRead(two).get("creditorRef").asString();
        assertThat(refOne).isNotEqualTo(refTwo);
        for (String id : new String[] {one, two}) {
            String caseRead = mvc.perform(get("/process/v1/payments/" + id).with(satish())).andReturn().getResponse().getContentAsString();
            assertThat(caseRead).doesNotContain("OVERSEAS1", "creditorRef", refOne.substring(refOne.lastIndexOf(':') + 1),
                    refTwo.substring(refTwo.lastIndexOf(':') + 1));
        }
        confirm(one);
        confirm(two);
        awaitFinished(one);
        awaitFinished(two);
    }

    @Test
    void OVS_338_aBeneficiaryTypedWithDecomposedLettersIsStoredAndBoundInNormalForm() throws Exception {
        String decomposed = "Zoe\u0308 Mu\u0308ller";
        String id = paymentId(start("k-digest-3", swift(135_000, decomposed, "US")));
        confirm(id);
        awaitFinished(id);
        assertThat(downstream.orders.get(id).overseas().beneficiaryName()).isEqualTo("Zo\u00eb M\u00fcller");
    }

    @Test
    void OVS_338_aFieldThatIsNotBoundIsRefusedAndNothingIsStarted() throws Exception {
        String extra = swift(135_000, "Jane Smith", "US").replace("\"accountNumber\":\"123456789012\"",
                "\"accountNumber\":\"123456789012\",\"nickname\":\"Jane\"");
        assertThat(start("k-digest-4", extra).getResponse().getStatus()).isEqualTo(422);
        assertThat(downstream.calls).doesNotContain("createOrder");
    }
}
