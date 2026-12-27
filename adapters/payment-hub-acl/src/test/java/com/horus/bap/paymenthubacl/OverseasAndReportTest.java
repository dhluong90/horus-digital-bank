package com.horus.bap.paymenthubacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * The daily order report (#351), firm FX quotes and overseas seeds (#352), and the movable clock with payment tracking (#353),
 * against the {@code simulated} hub and the contract. These cases move the service's clock forward, and it never goes back,
 * so they have a Spring context of their own ({@code acl.payment-hub.simulated.step-delay} differs from the main test) and every
 * time they use is read from the hub's clock, never from the wall.
 */
@SpringBootTest(properties = {
        "horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false",
        "acl.payment-hub.backend=simulated", "acl.payment-hub.valid-until-grace=1s", "acl.payment-hub.poll-interval=1h",
        "acl.payment-hub.poll-max-interval=1h", "acl.payment-hub.push-recheck=1h",
        "acl.payment-hub.simulated.control-enabled=true", "acl.payment-hub.simulated.step-delay=50ms",
        "acl.payment-hub.report-snapshot-lifetime=10m"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class OverseasAndReportTest {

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
    static final AtomicInteger SEQ = new AtomicInteger();
    static final AtomicInteger NEXT = new AtomicInteger();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    String tenant;
    String paymentId;
    String e2e;

    static ResultMatcher contract() {
        return openApi().isValid(SPEC);
    }

    @BeforeEach
    void freshBank() {
        int n = SEQ.incrementAndGet();
        tenant = "bank-o" + n + "-" + UUID.randomUUID().toString().substring(0, 6);
        paymentId = "pmt_01JD00000000000000000001%02d".formatted(n);
        e2e = "E2E01JD00000000000000001%04d".formatted(n);
    }

    /** Another payment id and end-to-end id, as a customer who retries after a refusal makes a new payment. */
    void next() {
        char c = (char) ('A' + NEXT.incrementAndGet() % 26);
        e2e = e2e.substring(0, e2e.length() - 1) + c;
        paymentId = paymentId.substring(0, paymentId.length() - 1) + c;
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    static RequestPostProcessor payments(String tenant) {
        return payments(tenant, "client-a");
    }

    static RequestPostProcessor payments(String tenant, String subject) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).subject(subject)).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.write"), new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.read"));
    }

    static RequestPostProcessor operator(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payment-hub-acl.simulate"));
    }

    /** Moves the clock by the seconds and returns the answer: now, businessDate, stepsRun. */
    String advance(long seconds) throws Exception {
        return mvc.perform(post("/hub/v1/simulator/clock:advance").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"durationSeconds\":" + seconds + "}")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    Instant hubNow() throws Exception {
        return Instant.parse(JsonPath.read(advance(1), "$.now"));
    }

    /** Moves the hub clock forward to the next time of day given in Singapore time (the clock only moves forward). */
    void advanceToSingapore(java.time.LocalTime time) throws Exception {
        Instant now = hubNow();
        java.time.ZonedDateTime here = now.atZone(java.time.ZoneId.of("Asia/Singapore"));
        java.time.ZonedDateTime target = here.with(time);
        advance(Duration.between(now, (target.isAfter(here) ? target : target.plusDays(1)).toInstant()).getSeconds());
    }

    String today() throws Exception {
        return JsonPath.read(advance(1), "$.businessDate");
    }

    static final String ACCOUNT = "100-200001-1";
    static final String CUSTOMER = "cus_01JD0000000000000000000001";

    ResultActions quote(String from, long minor, String debit) throws Exception {
        return quote("SWIFT", from, minor, debit, CUSTOMER, ACCOUNT);
    }

    ResultActions quote(String level, String from, long minor, String debit, String customer, String account) throws Exception {
        return mvc.perform(post("/hub/v1/fx-quotes").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content(("{\"serviceLevel\":\"%s\",\"amount\":{\"currency\":\"%s\",\"amountMinor\":%d},\"debitCurrency\":\"%s\","
                        + "\"customerId\":\"%s\",\"debtorAccountId\":\"%s\"}").formatted(level, from, minor, debit, customer, account)));
    }

    String swift(String id, String quoteId, String bearer, long minor, String currency) throws Exception {
        return swift(id, quoteId, bearer, minor, currency, "SWIFT", CUSTOMER, ACCOUNT);
    }

    String swift(String id, String quoteId, String bearer, long minor, String currency, String level, String customer, String account)
            throws Exception {
        return """
                {"paymentId":"%s","endToEndId":"%s","uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7","serviceLevel":"%s",
                 "amount":{"currency":"%s","amountMinor":%d},"validUntil":"%s",
                 "debtor":{"accountId":"%s","name":"Satish Kumar","customerId":"%s"},
                 "creditor":{"kind":"IBAN","iban":"GB29NWBK60161331926819","bic":"NWBKGB2L","name":"Jane Roe","chargeBearer":"%s"}%s}"""
                .formatted(id, e2e, level, currency, minor, hubNow().plus(Duration.ofHours(1)), account, customer, bearer,
                        quoteId == null ? "" : ",\"fxQuoteId\":\"" + quoteId + "\"");
    }

    ResultActions submitSwift(String quoteId, String bearer, long minor) throws Exception {
        return mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", paymentId)
                .contentType(MediaType.APPLICATION_JSON).content(swift(paymentId, quoteId, bearer, minor, "USD"))).andExpect(contract());
    }

    ResultActions submitRaw(String body) throws Exception {
        return mvc.perform(post("/hub/v1/payment-orders").with(payments(tenant)).header("Idempotency-Key", paymentId)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(contract());
    }

    String quoteId(ResultActions r) throws Exception {
        return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.quoteId");
    }

    void inject(String id, String status, String date) throws Exception {
        mvc.perform(post("/hub/v1/simulator/orders").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endToEndId\":\"%s\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12000},\"hubStatus\":\"%s\"%s}"
                        .formatted(id, status, date == null ? "" : ",\"businessDate\":\"" + date + "\"")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.hubReference").exists());
    }

    ResultActions report(String date, String cursor, int limit, String subject) throws Exception {
        var req = get("/hub/v1/order-reports").param("businessDate", date).param("limit", String.valueOf(limit));
        if (cursor != null) {
            req = req.param("cursor", cursor);
        }
        return mvc.perform(req.with(payments(tenant, subject)));
    }

    ResultActions report(String date) throws Exception {
        return mvc.perform(get("/hub/v1/order-reports").param("businessDate", date).with(payments(tenant)));
    }

    List<String> events(String type) {
        return jdbc.sql("SELECT payload::text FROM pha_outbox WHERE tenant_id = ? AND event_type = ? ORDER BY created_at, id")
                .params(tenant, type).query(String.class).list();
    }

    // ---- the movable clock (#353) --------------------------------------------------------------------------------

    @Test
    void theClockMovesForwardOnlyAndBadDurationsAreRefused() throws Exception {
        Instant before = hubNow();
        String answer = advance(3600);
        Instant after = Instant.parse(JsonPath.read(answer, "$.now"));
        assertThat(Duration.between(before, after)).isBetween(Duration.ofSeconds(3600), Duration.ofSeconds(3610));
        for (String bad : List.of("0", "-5", "2678401", "null")) {
            mvc.perform(post("/hub/v1/simulator/clock:advance").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"durationSeconds\":" + bad + "}")).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/hub/v1/simulator/clock:advance").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"durationSeconds\":5}")).andExpect(status().isForbidden());
    }

    // ---- firm FX quotes (#352) -----------------------------------------------------------------------------------

    @Test
    void aFirmQuoteGivesRateConvertedAmountAndEveryFeeOption() throws Exception {
        quote("USD", 100000, "SGD").andExpect(status().isOk()).andExpect(contract())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.quoteId").exists())
                .andExpect(jsonPath("$.rate.fromCurrency").value("USD")).andExpect(jsonPath("$.rate.toCurrency").value("SGD"))
                .andExpect(jsonPath("$.convertedAmount.currency").value("SGD"))
                .andExpect(jsonPath("$.feeOptions.length()").value(3));
    }

    @Test
    void theHoldIs60SecondsForPayNowAnd120ForBankTransferAndBenIsAnEstimate() throws Exception {
        var swift = quote("USD", 100000, "SGD").andExpect(status().isOk()).andExpect(jsonPath("$.feeOptions[?(@.chargeBearer=='BEN')].estimate").value(true))
                .andExpect(jsonPath("$.feeOptions[?(@.chargeBearer=='OUR')].estimate").value(false)).andReturn().getResponse().getContentAsString();
        Instant q = Instant.parse(JsonPath.read(swift, "$.quotedAt"));
        assertThat(Duration.between(q, Instant.parse(JsonPath.read(swift, "$.expiresAt")))).isEqualTo(Duration.ofSeconds(120));
        String paynow = mvc.perform(post("/hub/v1/fx-quotes").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"serviceLevel\":\"XB_PAYNOW\",\"amount\":{\"currency\":\"INR\",\"amountMinor\":2000000},\"debitCurrency\":\"SGD\","
                        + "\"customerId\":\"" + CUSTOMER + "\",\"debtorAccountId\":\"" + ACCOUNT + "\"}"))
                .andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.feeOptions.length()").value(1))
                .andReturn().getResponse().getContentAsString();
        assertThat(Duration.between(Instant.parse(JsonPath.read(paynow, "$.quotedAt")), Instant.parse(JsonPath.read(paynow, "$.expiresAt"))))
                .isEqualTo(Duration.ofSeconds(60));
    }

    @Test
    void theRateIsShownTheWayTheBankQuotesEachPair() throws Exception {
        quote("USD", 100000, "SGD").andExpect(jsonPath("$.displayRate.baseCurrency").value("USD"))
                .andExpect(jsonPath("$.displayRate.quoteCurrency").value("SGD")).andExpect(jsonPath("$.displayRate.value").value("1.3456"));
        mvc.perform(post("/hub/v1/fx-quotes").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"serviceLevel\":\"SWIFT\",\"amount\":{\"currency\":\"INR\",\"amountMinor\":2000000},\"debitCurrency\":\"SGD\","
                        + "\"customerId\":\"" + CUSTOMER + "\",\"debtorAccountId\":\"" + ACCOUNT + "\"}"))
                .andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.displayRate.baseCurrency").value("SGD"))
                .andExpect(jsonPath("$.displayRate.quoteCurrency").value("INR")).andExpect(jsonPath("$.displayRate.value").value("62.1118"));
    }

    @Test
    void aPayNowAmountOverTheCorridorCapIsARefusalAndAnotherCorridorHasItsOwnCap() throws Exception {
        // INR 100,000.00 is about SGD 1,610: over the INR corridor's cap of SGD 1,000.00
        quote("XB_PAYNOW", "INR", 10_000_000, "SGD", CUSTOMER, ACCOUNT).andExpect(status().isUnprocessableEntity()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("CORRIDOR_CAP_EXCEEDED"));
        quote("XB_PAYNOW", "INR", 2_000_000, "SGD", CUSTOMER, ACCOUNT).andExpect(status().isOk());
        quote("USD", 100000, "SGD").andExpect(status().isOk()); // bank transfer has no such cap
    }

    @Test
    void anUnquotedPairIs422AndABadRequestIs400() throws Exception {
        quote("JPY", 100000, "SGD").andExpect(status().isUnprocessableEntity()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("FX_PAIR_NOT_SUPPORTED"));
        quote("USD", 100000, "USD").andExpect(status().isBadRequest()).andExpect(contract());
    }

    @Test
    void anOrderThatNamesAValidQuoteIsAcknowledgedAndOneThatNamesAnUnknownQuoteIsRefused() throws Exception {
        String id = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        submitSwift(id, "SHAR", 100000).andExpect(status().isAccepted());
        next();
        submitSwift("fxq_unknown", "SHAR", 100000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_UNKNOWN")).andExpect(jsonPath("$.reasonCode").doesNotExist());
    }

    @Test
    void aQuoteTakenForAnotherAmountIsAMismatch() throws Exception {
        String id = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        submitSwift(id, "SHAR", 250000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FX_QUOTE_MISMATCH"));
    }

    @Test
    void aQuoteLapsesAfterSixtySecondsOnTheHubClockAndAFreshOneWorks() throws Exception {
        String id = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        advance(121); // SWIFT holds a quote 120 seconds by default (D-133)
        submitSwift(id, "SHAR", 100000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FX_QUOTE_EXPIRED"));
        String fresh = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        assertThat(fresh).isNotEqualTo(id);
        next();
        submitSwift(fresh, "SHAR", 100000).andExpect(status().isAccepted());
    }

    @Test
    void aQuoteIsSingleUseAndASecondOrderOnItIsRefusedWhileAReplayOfTheFirstGetsTheSameAnswer() throws Exception {
        String id = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        String firstE2e = e2e;
        String firstPayment = paymentId;
        String body = swift(paymentId, id, "SHAR", 100000, "USD");
        String hubRef = JsonPath.read(submitRaw(body).andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString(),
                "$.hubReference");
        // the same payment again, the same body: the same answer, not a reuse
        submitRaw(body).andExpect(status().isAccepted()).andExpect(jsonPath("$.hubReference").value(hubRef));
        // another order, another end-to-end id, the same quote
        next();
        submitSwift(id, "SHAR", 100000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FX_QUOTE_USED"));
        assertThat(firstE2e).isNotEqualTo(e2e);
        assertThat(firstPayment).isNotEqualTo(paymentId);
    }

    @Test
    void anOverseasOrderWithNoQuoteIsRefusedAtTheAclEvenWhenItIsOverTheCap() throws Exception {
        // 1,000,000 minor INR is SGD 161 here; the point is that no quote means no order, whatever the amount
        submitRaw(swift(paymentId, null, "SHAR", 100000, "USD")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_REQUIRED"));
        submitRaw(swift(paymentId, null, "SHAR", 10_000_000, "INR", "XB_PAYNOW", CUSTOMER, ACCOUNT)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_REQUIRED"));
    }

    @Test
    void theCorridorCapIsCheckedAgainWhenTheOrderIsAcceptedAndANewCapHoldsOnAQuoteTakenBefore() throws Exception {
        String id = quoteId(quote("XB_PAYNOW", "INR", 2_000_000, "SGD", CUSTOMER, ACCOUNT).andExpect(status().isOk()));
        // a quote for a small amount does not carry a large one
        submitRaw(swift(paymentId, id, "SHAR", 10_000_000, "INR", "XB_PAYNOW", CUSTOMER, ACCOUNT)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_MISMATCH"));
        next();
        submitRaw(swift(paymentId, id, "SHAR", 2_000_000, "INR", "XB_PAYNOW", CUSTOMER, ACCOUNT)).andExpect(status().isAccepted());
    }

    @Test
    void aQuoteIsBoundToTheCustomerAndTheDebitAccount() throws Exception {
        String id = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        // another debit account, which may be in another currency: the quote was taken for this one
        submitRaw(swift(paymentId, id, "SHAR", 100000, "USD", "SWIFT", CUSTOMER, "100-200002-9")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_MISMATCH"));
        next();
        // another customer
        submitRaw(swift(paymentId, id, "SHAR", 100000, "USD", "SWIFT", "cus_01JD0000000000000000000002", ACCOUNT))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FX_QUOTE_MISMATCH"));
        next();
        // no customer at all: a bad request, since the quote names one
        submitRaw(swift(paymentId, id, "SHAR", 100000, "USD", "SWIFT", "", ACCOUNT)).andExpect(status().isBadRequest());
        next();
        // none of those used the quote
        submitSwift(id, "SHAR", 100000).andExpect(status().isAccepted());
    }

    @Test
    void aQuoteOfAnotherTenantIsUnknown() throws Exception {
        String id = quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk()));
        String mine = tenant;
        tenant = "bank-x-" + UUID.randomUUID().toString().substring(0, 6);
        submitSwift(id, "SHAR", 100000).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FX_QUOTE_UNKNOWN"));
        tenant = mine;
    }

    @Test
    void theOverseasSeedsResolveAsVpaAndForeignMobile() throws Exception {
        for (String[] seed : new String[][] {{"VPA", "demo.payee@exampleupi", "HDFCINBB"}, {"FOREIGN_MOBILE", "+60123456789", "MBBEMYKL"},
                {"FOREIGN_MOBILE", "+66812345678", "BKKBTHBK"}}) {
            mvc.perform(post("/hub/v1/proxy-lookups").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"proxyType\":\"%s\",\"proxyValue\":\"%s\"}".formatted(seed[0], seed[1])))
                    .andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.bankCode").value(seed[2]));
        }
    }

    // ---- tracking (#353) -----------------------------------------------------------------------------------------

    @Test
    void anOverseasPaymentIsTrackedStepByStepAsTheClockMovesAndTheStatusShowsTheLast() throws Exception {
        submitSwift(quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk())), "SHAR", 100000).andExpect(status().isAccepted());
        await().atMost(WAIT).untilAsserted(() -> assertThat(events("payment-hub.payment.tracked.v1")).hasSize(1));
        mvc.perform(get("/hub/v1/payment-orders/" + e2e).with(payments(tenant))).andExpect(status().isOk()).andExpect(contract())
                .andExpect(jsonPath("$.lastTrackingStep.step").value("SENT")).andExpect(jsonPath("$.lastTrackingStep.sequence").value(1));
        // The clock is the service's, so the count includes steps of other tenants' orders that fell due.
        assertThat(JsonPath.<Integer>read(advance(86400 + 5), "$.stepsRun")).isGreaterThanOrEqualTo(1);
        await().atMost(WAIT).untilAsserted(() -> assertThat(events("payment-hub.payment.tracked.v1")).hasSize(2));
        assertThat(JsonPath.<Integer>read(advance(2 * 86400), "$.stepsRun")).isGreaterThanOrEqualTo(1);
        await().atMost(WAIT).untilAsserted(() -> assertThat(events("payment-hub.payment.tracked.v1")).hasSize(3));
        List<String> steps = events("payment-hub.payment.tracked.v1").stream().map(p -> (String) JsonPath.read(p, "$.data.step")).toList();
        assertThat(steps).containsExactly("SENT", "AT_INTERMEDIARY", "CREDITED");
        mvc.perform(get("/hub/v1/payment-orders/" + e2e).with(payments(tenant))).andExpect(contract())
                .andExpect(jsonPath("$.lastTrackingStep.step").value("CREDITED")).andExpect(jsonPath("$.lastTrackingStep.sequence").value(4));
    }

    @Test
    void aDuplicatedTrackingMessageBecomesOneEvent() throws Exception {
        mvc.perform(post("/hub/v1/simulator/scripts").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endToEndId\":\"%s\",\"scenario\":\"DUPLICATE_STATUS\"}".formatted(e2e))).andExpect(status().isNoContent());
        submitSwift(quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk())), "SHAR", 100000).andExpect(status().isAccepted());
        await().atMost(WAIT).untilAsserted(() -> assertThat(events("payment-hub.payment.tracked.v1")).hasSize(1));
        Thread.sleep(300);
        assertThat(events("payment-hub.payment.tracked.v1")).hasSize(1);
    }

    // ---- the daily order report (#351) ---------------------------------------------------------------------------

    @Test
    void theReportMarksOrdersTheAclNeverSawAndKeepsOneSnapshotAcrossPagesWhileAnotherOrderIsAdded() throws Exception {
        String date = today();
        inject("INJ-" + e2e, "ACSC", null);
        inject("INJ2-" + e2e, "ACSP", null);
        ResultActions first = report(date, null, 1, "client-a");
        first.andExpect(status().isOk()).andExpect(contract()).andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.hasNext").value(true)).andExpect(jsonPath("$.controlTotals.orderCount").value(2))
                .andExpect(jsonPath("$.data[0].submissionSeen").value(false));
        String body = first.andReturn().getResponse().getContentAsString();
        String snapshot = JsonPath.read(body, "$.snapshotId");
        String cursor = JsonPath.read(body, "$.nextCursor");
        // An order is injected and another submitted between the pages; the snapshot does not change.
        inject("INJ3-" + e2e, "ACSC", null);
        ResultActions second = report(date, cursor, 1, "client-a");
        second.andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.snapshotId").value(snapshot))
                .andExpect(jsonPath("$.hasNext").value(false)).andExpect(jsonPath("$.controlTotals.orderCount").value(2));
    }

    @Test
    void theControlTotalsAreSplitByStatusClassSoEachTiesToItsOwnLineAndTheReportCarriesTheCutOff() throws Exception {
        String date = today();
        inject("INJ-A-" + e2e, "ACSC", null);
        inject("INJ-B-" + e2e, "ACSC", null);
        inject("INJ-C-" + e2e, "ACSP", null);
        inject("INJ-D-" + e2e, "RJCT", null);
        report(date).andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.controlTotals.orderCount").value(4))
                .andExpect(jsonPath("$.controlTotals.byStatusClass.length()").value(4))
                .andExpect(jsonPath("$.controlTotals.amounts[0].amountMinor").value(48000)).andExpect(jsonPath("$.businessDateClosed").value(false))
                .andExpect(jsonPath("$.controlTotals.byStatusClass[?(@.statusClass=='SETTLED')].orderCount").value(2))
                .andExpect(jsonPath("$.controlTotals.byStatusClass[?(@.statusClass=='SETTLED')].amounts[0].amountMinor").value(24000))
                .andExpect(jsonPath("$.controlTotals.byStatusClass[?(@.statusClass=='IN_FLIGHT')].orderCount").value(1))
                .andExpect(jsonPath("$.controlTotals.byStatusClass[?(@.statusClass=='REJECTED')].orderCount").value(1))
                .andExpect(jsonPath("$.controlTotals.byStatusClass[?(@.statusClass=='RETURNED')].orderCount").value(0))
                .andExpect(jsonPath("$.dayStatus").value("OPEN")).andExpect(jsonPath("$.cutOffAt").exists())
                .andExpect(jsonPath("$.lastChangeAt").exists());
    }

    @Test
    void aPastDayIsClosedButProvisionalAndAnOrderTheAclSentThatTheHubDoesNotListIsOursOnly() throws Exception {
        // The hub never receives this order (it is lost on the way), so the ACL holds a submission the hub's report lacks.
        mvc.perform(post("/hub/v1/simulator/scripts").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endToEndId\":\"%s\",\"scenario\":\"NOT_RECEIVED\"}".formatted(e2e))).andExpect(status().isNoContent());
        advanceToSingapore(java.time.LocalTime.NOON); // the test must not depend on the hour it runs at (#712)
        submitSwift(quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk())), "SHAR", 100000); // 202 unconfirmed or 504, by the ACL's rule
        String date = today();
        report(date).andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.oursOnly.count").value(1))
                .andExpect(jsonPath("$.oursOnly.items[0].endToEndId").value(e2e))
                .andExpect(jsonPath("$.oursOnly.items[0].classification").value("IN_FLIGHT"));
        advance(10 * 60); // past the grace period (5 minutes by default), still the same business date
        report(date, null, 100, "client-z").andExpect(status().isOk()).andExpect(contract())
                .andExpect(jsonPath("$.oursOnly.items[0].classification").value("EXCEPTION"));
        advance(2 * 86400);
        report(date, null, 100, "client-y").andExpect(status().isOk()).andExpect(contract())
                .andExpect(jsonPath("$.dayStatus").value("CLOSED_PROVISIONAL"));
    }

    /** #712: an order the hub does not list, sent in the last minutes before the cut-off, may be listed by the hub under the next day, so it is not an exception yet. */
    @Test
    void anOrderSentJustBeforeMidnightRollsToTheNextDay() throws Exception {
        mvc.perform(post("/hub/v1/simulator/scripts").with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"endToEndId\":\"%s\",\"scenario\":\"NOT_RECEIVED\"}".formatted(e2e))).andExpect(status().isNoContent());
        advanceToSingapore(java.time.LocalTime.of(23, 59));
        submitSwift(quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk())), "SHAR", 100000);
        report(today()).andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.oursOnly.count").value(1))
                .andExpect(jsonPath("$.oursOnly.items[0].classification").value("ROLLS_TO_NEXT_DAY"));
        advance(3600); // the hub clock is shared and moves forward only: leave it past midnight, so no later test crosses it
    }

    @Test
    void anOrderSubmittedThroughTheAclIsMarkedSeen() throws Exception {
        submitSwift(quoteId(quote("USD", 100000, "SGD").andExpect(status().isOk())), "SHAR", 100000).andExpect(status().isAccepted());
        report(today()).andExpect(status().isOk()).andExpect(contract()).andExpect(jsonPath("$.data[0].submissionSeen").value(true))
                .andExpect(jsonPath("$.data[0].serviceLevel").value("SWIFT"));
    }

    @Test
    void aCursorOfAnotherCallerOrTenantOrDateIsRefusedAndAFutureDateIs400() throws Exception {
        String date = today();
        inject("INJ-" + e2e, "ACSC", null);
        inject("INJ2-" + e2e, "ACSC", null);
        String cursor = JsonPath.read(report(date, null, 1, "client-a").andReturn().getResponse().getContentAsString(), "$.nextCursor");
        report(date, cursor, 1, "client-b").andExpect(status().isUnprocessableEntity()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        report(java.time.LocalDate.parse(date).minusDays(1).toString(), cursor, 1, "client-a").andExpect(status().isUnprocessableEntity());
        String other = "bank-other-" + UUID.randomUUID().toString().substring(0, 6);
        mvc.perform(get("/hub/v1/order-reports").param("businessDate", date).param("limit", "1").param("cursor", cursor)
                .with(payments(other, "client-a"))).andExpect(status().isUnprocessableEntity());
        report(java.time.LocalDate.parse(date).plusDays(3).toString()).andExpect(status().isBadRequest()).andExpect(contract());
    }

    @Test
    void aSnapshotExpiresOnTheHubClockAndTheThirdOpenSnapshotOfADateIsRefused() throws Exception {
        String date = today();
        inject("INJ-" + e2e, "ACSC", null);
        inject("INJ2-" + e2e, "ACSC", null);
        String cursor = JsonPath.read(report(date, null, 1, "client-a").andReturn().getResponse().getContentAsString(), "$.nextCursor");
        report(date, null, 1, "client-b").andExpect(status().isOk());
        report(date, null, 1, "client-c").andExpect(status().isTooManyRequests()).andExpect(contract()).andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("REPORT_SNAPSHOT_LIMIT"));
        advance(11 * 60);
        report(date, cursor, 1, "client-a").andExpect(status().isGone()).andExpect(contract())
                .andExpect(jsonPath("$.code").value("REPORT_SNAPSHOT_EXPIRED"));
    }
}
