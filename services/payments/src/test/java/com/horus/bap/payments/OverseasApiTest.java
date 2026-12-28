package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.adapter.in.kafka.HubEventConsumer;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OverseasTrackingUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.v2.FxQuote.DisplayRate;
import com.horus.bap.payments.domain.model.v2.FxQuote.FeeOption;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/**
 * Overseas payments (M6, #333 to #336), against a real PostgreSQL and the OpenAPI contract, with the hub and the core replaced.
 * Satish (C-1001) asks for a firm quote, confirms on it and pays once: USD 1,000 over SWIFT, and a number in India over the PayNow link.
 * The rate, the fees and the caps are the demo values of application.yml; none is a price list.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class OverseasApiTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payments");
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

    static final String SPEC = "api/openapi.yaml";
    static final String ACC = "acc_01JD00000000000000000000A1";
    static final String LIM = "lim_01JD00000000000000000000X1";
    static final String INDIA_MOBILE = "+919876543210";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired OrderV2UseCase orders;
    @Autowired OverseasTrackingUseCase tracking;
    @MockitoBean PaymentHub hub;
    @MockitoBean CoreHolds holds;
    @MockitoBean CoreAccounts core;
    @MockitoBean com.horus.bap.payments.application.port.out.CustomerStepUp stepUp;

    final AtomicInteger quoteSeq = new AtomicInteger();

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_idempotency, pay_outbox, pay_hub_inbox, pay_proxy_lookup, pay_proxy_lookup_budget, "
                + "pay_fx_quote, pay_order_tracking, pay_step_up_use").update();
        when(core.facts("bank-a", ACC)).thenReturn(Optional.of(new AccountFacts(ACC, "C-1001", "EVERYDAY", "SGD", "ACTIVE", List.of())));
    }

    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.write"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.read"));
    }

    static RequestPostProcessor service() {
        return service("bank-a");
    }

    /** The signed-in customer: the quote and the tracking take the party from the token, never from the request. */
    static RequestPostProcessor customer(String party) {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", party))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    static RequestPostProcessor customer(String party, String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant).claim("customer_id", party))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:write"), new SimpleGrantedAuthority("SCOPE_payments:read"));
    }

    private static Money sgd(long minor) {
        return Money.ofMinor("SGD", minor);
    }

    /** The hub's answer to a quote request: converted at {@code rate}, fees of the demo table (SWIFT OUR 35.00, SHA 15.00, BEN 0.00; PayNow SHA 0.50). */
    private void hubQuotes(String level, String creditCcy, long creditMinor, long convertedMinor, Instant expiresAt) {
        hubQuotes(level, creditCcy, creditMinor, convertedMinor, expiresAt, 3500);
    }

    private void hubQuotes(String level, String creditCcy, long creditMinor, long convertedMinor, Instant expiresAt, long our) {
        boolean swift = level.equals("SWIFT");
        long sha = swift ? 1500 : 50;
        List<FeeOption> options = swift
                ? List.of(new FeeOption("OUR", sgd(our), sgd(convertedMinor + our), false),
                        new FeeOption("SHA", sgd(sha), sgd(convertedMinor + sha), false),
                        new FeeOption("BEN", sgd(0), sgd(convertedMinor), true))
                : List.of(new FeeOption("SHA", sgd(sha), sgd(convertedMinor + sha), false));
        when(hub.requestFxQuote(eq("bank-a"), any())).thenAnswer(i -> new PaymentHub.Quoted(new PaymentHub.HubQuote(
                "fxq-" + quoteSeq.incrementAndGet(), level, Money.ofMinor(creditCcy, creditMinor), "1.3412", sgd(convertedMinor), options,
                new DisplayRate("USD", "SGD", "1.3412"), Instant.now(), expiresAt)));
    }

    private ResultActions quote(String type, String country, String ccy, long minor) throws Exception {
        return mvc.perform(post("/api/v2/fx-quotes").with(customer("C-1001")).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"paymentType":"%s","debtorAccount":{"accountId":"%s"},"country":"%s",
                         "creditAmount":{"currency":"%s","amountMinor":%d}}""".formatted(type, ACC, country, ccy, minor)));
    }

    private String quoteId(ResultActions r) throws Exception {
        return json.readTree(r.andReturn().getResponse().getContentAsString()).get("quoteId").asText();
    }

    static String pid(int n) {
        return "pmt_01JD000000000000000000M6%02d".formatted(n);
    }

    private static String swiftCreditor(String quoteId, String bearer, String extra) {
        return """
                {"kind":"OVERSEAS","route":"SWIFT","country":"US","fxQuoteRef":"%s","chargeBearer":"%s",
                 "creditAmount":{"currency":"USD","amountMinor":100000}%s,
                 "beneficiary":{"name":"Jane Roe","accountNumber":"123456789012",
                   "address":{"townName":"New York","country":"US"}},
                 "bank":{"bic":"CHASUS33","localClearingCode":"021000021"}}""".formatted(quoteId, bearer, extra);
    }

    /** TEST KEYS ONLY: the key of tenant bank-a the way payment-process holds it (the same fixture file). */
    static final com.horus.bap.commons.binding.CreditorKeys KEYS = new com.horus.bap.commons.binding.FileCreditorKeys(
            java.nio.file.Path.of("src/test/resources/binding/creditor-keys-test.properties"));

    /** What payment-process sends: the creditor and the digest it made of it for this payment id and type. A creditor that cannot be bound is sent as it is. */
    @SuppressWarnings("unchecked")
    private String withRef(int n, String type, String creditor) throws Exception {
        Map<String, Object> c = json.readValue(creditor, Map.class);
        if (!"OVERSEAS".equals(c.get("kind")) || c.containsKey("creditorRef")) {
            return creditor;
        }
        Map<String, Object> bound = new java.util.LinkedHashMap<>();
        for (String k : List.of("country", "beneficiary", "bank", "creditAmount", "chargeBearer", "purposeCode")) {
            if (c.containsKey(k)) {
                bound.put(k, c.get(k));
            }
        }
        bound.put("quoteId", c.get("fxQuoteRef"));
        try {
            c.put("creditorRef", com.horus.bap.commons.binding.CreditorBinding.ref(KEYS.active("bank-a").orElseThrow(), "bank-a", pid(n), type, bound));
        } catch (RuntimeException notBindable) {
            return creditor;
        }
        return json.writeValueAsString(c);
    }

    private ResultActions createOrder(int n, String type, long amountMinor, String creditor) throws Exception {
        creditor = withRef(n, type, creditor);
        String body = """
                {"paymentId":"%s","paymentType":"%s","partyId":"C-1001",
                 "debtorAccount":{"accountId":"%s","name":"Satish Kumar"},
                 "amount":{"currency":"SGD","amountMinor":%d},
                 "creditor":%s,
                 "remittance":{"unstructured":"Tuition"},
                 "uetr":"7c9e6679-7425-40de-944b-e07fc1f90a%02d","endToEndId":"E2E01JD000000000000000000M6%02d"}"""
                .formatted(pid(n), type, ACC, amountMinor, creditor, n, n);
        return mvc.perform(post("/api/v2/payment-orders").with(service()).header("Idempotency-Key", "c" + n)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions call(int n, String op, String key, String body) throws Exception {
        var req = post("/api/v2/payment-orders/" + pid(n) + op).with(service()).header("Idempotency-Key", key);
        if (body != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(req);
    }

    private void authorise(int n, String display) throws Exception {
        call(n, ":validate", "v" + n, "{\"creditorDisplayName\":\"" + display + "\"}").andExpect(status().isOk());
        // a payee abroad is new each time: he confirms, then the order is authorised (D-122)
        call(n, ":request-authorisation", "ra" + n, "{}").andExpect(status().isOk());
        org.mockito.Mockito.when(stepUp.consume(anyString(), anyString(), anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(new com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed("sup_" + pid(n), "PASSKEY", Instant.now()));
        call(n, ":sign", "sg" + n, "{\"stepUpToken\":\"sut_newpayeenewpayeenewpayeenewpayeenew00000\"}").andExpect(status().isOk());
        call(n, ":authorise", "a" + n, "{\"limitReservationId\":\"" + LIM + "\"}").andExpect(status().isOk());
    }

    private void sendAccepted() {
        when(hub.submit(eq("bank-a"), any())).thenReturn(new Acknowledged(
                new HubUpdate(HubStatus.ACCP, "HUB-90", null, null, Instant.now(), 1L, null)));
    }

    // ---- #333 the firm quote ------------------------------------------------------------------------------------------------

    @Test
    void satishAsksForUsd1000AndGetsAFirmQuoteWithThreeWaysToPayTheCharges() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        quote("SG_SWIFT_OUT", "US", "USD", 100000).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.quoteId").value("fxq-1"))
                .andExpect(jsonPath("$.convertedAmount.amountMinor").value(134120))
                .andExpect(jsonPath("$.feeOptions.length()").value(3))
                .andExpect(jsonPath("$.feeOptions[?(@.chargeBearer=='OUR')].total.amountMinor").value(137620))
                .andExpect(jsonPath("$.feeOptions[?(@.chargeBearer=='BEN')].estimate").value(true))
                .andExpect(jsonPath("$.displayRate.value").value("1.3412"));
    }

    @Test
    void aQuoteIsNeverGivenForAnAccountThatIsNotTheCustomersOwn() throws Exception {
        when(core.facts("bank-a", ACC)).thenReturn(Optional.of(new AccountFacts(ACC, "C-2002", "EVERYDAY", "SGD", "ACTIVE", List.of())));
        quote("SG_SWIFT_OUT", "US", "USD", 100000).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        verify(hub, never()).requestFxQuote(anyString(), any());
    }

    @Test
    void aPaymentOverTheCorridorCapIsRefusedAtTheQuoteAndNothingIsKept() throws Exception {
        // INR to India over PayNow: cap SGD 1,000.00 a payment; this one converts to SGD 1,000.01
        hubQuotes("XB_PAYNOW", "INR", 6_200_000, 100_001, Instant.now().plusSeconds(60));
        quote("SG_XB_PAYNOW", "IN", "INR", 6_200_000).andExpect(status().isUnprocessableEntity()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.code").value("CORRIDOR_CAP_EXCEEDED"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_fx_quote").query(Long.class).single()).isZero();
    }

    @Test
    void theCapIsPerCorridorAndAPaymentAtTheCapIsAccepted() throws Exception {
        for (String[] c : new String[][] {{"IN", "INR"}, {"MY", "MYR"}, {"TH", "THB"}}) {
            hubQuotes("XB_PAYNOW", c[1], 1_000_000, 100_000, Instant.now().plusSeconds(60));
            quote("SG_XB_PAYNOW", c[0], c[1], 1_000_000).andExpect(status().isOk());
        }
        // a currency the corridor does not pay, and a country the bank does not serve
        quote("SG_XB_PAYNOW", "IN", "MYR", 1000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_PAIR_NOT_SUPPORTED"));
        quote("SG_XB_PAYNOW", "FR", "EUR", 1000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORRIDOR_NOT_AVAILABLE"));
    }

    /** #338: the payments BFF calls with its customer-facing service scopes only (realm payments-bff-svc), never payments.write. */
    @Test
    void theBffsCustomerScopesOpenTheQuoteAndTheCorridorsButNotAnOrder() throws Exception {
        RequestPostProcessor bff = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payments.customer.read"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.customer.write"));
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        mvc.perform(post("/api/v2/fx-quotes").with(bff).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"paymentType":"SG_SWIFT_OUT","debtorAccount":{"accountId":"%s"},"country":"US",
                         "creditAmount":{"currency":"USD","amountMinor":100000}}""".formatted(ACC)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.quoteId").value("fxq-1"));
        mvc.perform(get("/api/v2/overseas/corridors").with(bff)).andExpect(status().isOk());
        mvc.perform(post("/api/v2/payment-orders").with(bff).header("Idempotency-Key", "bff-scope-ov").contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void theCorridorsListTellsTheAppWhatToAsk() throws Exception {
        mvc.perform(get("/api/v2/overseas/corridors").with(service())).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[?(@.country=='IN')].routes.length()").value(2))
                .andExpect(jsonPath("$.data[?(@.country=='GB')].routes[0].beneficiaryFields").value(
                        org.hamcrest.Matchers.hasItem(org.hamcrest.Matchers.hasItem("IBAN"))))
                .andExpect(jsonPath("$.data[?(@.country=='TH')].routes[0].cap.amountMinor").value(100000));
    }

    // ---- #335 SWIFT with purpose and fees -----------------------------------------------------------------------------------

    @Test
    void satishSendsUsd1000BySwiftAndTheHubGetsTheQuoteThePurposeAndTheChargeBearer() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000).andExpect(status().isOk()));

        String created = createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\""))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.creditor.fxQuoteRef").value(q))
                .andExpect(jsonPath("$.creditor.beneficiary.accountNumber").value("********9012"))
                .andReturn().getResponse().getContentAsString();
        assertThat(created).doesNotContain("123456789012");
        assertThat(jdbc.sql("SELECT payment_id FROM pay_fx_quote WHERE quote_id = ?").param(q).query(String.class).single()).isEqualTo(pid(1));

        authorise(1, "Jane Roe");
        sendAccepted();
        call(1, ":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        Instruction i = sent.getValue();
        assertThat(i.serviceLevel()).isEqualTo("SWIFT");
        assertThat(i.amount()).isEqualTo(Money.ofMinor("USD", 100000));
        assertThat(i.overseas().fxQuoteId()).isEqualTo(q);
        assertThat(i.overseas().purposeCode()).isEqualTo("SUPP");
        assertThat(i.overseas().chargeBearer()).isEqualTo("DEBT");
        assertThat(i.overseas().bic()).isEqualTo("CHASUS33");
        assertThat(i.overseas().customerId()).isEqualTo("C-1001");
        assertThat(i.validUntil()).isBeforeOrEqualTo(Instant.now().plusSeconds(61));
    }

    @Test
    void eachWayToPayTheChargesDebitsItsOwnTotalAndAnotherTotalIsRefused() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        int n = 1;
        for (String[] b : new String[][] {{"DEBT", "137620"}, {"SHAR", "135620"}, {"CRED", "134120"}}) {
            String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
            // the total of another option is a mismatch and keeps the quote free
            createOrder(n, "SG_SWIFT_OUT", 1, swiftCreditor(q, b[0], ",\"purposeCode\":\"SUPP\"")).andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.code").value("FX_QUOTE_MISMATCH"));
            createOrder(n, "SG_SWIFT_OUT", Long.parseLong(b[1]), swiftCreditor(q, b[0], ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated())
                    .andExpect(jsonPath("$.creditor.chargeBearer").value(b[0]));
            n++;
        }
    }

    /** #338: the app picks the way the quote shows it (SHA); the order keeps the order's word (SHAR) and debits that option's total. */
    @Test
    void aChargeBearerSaidAsTheQuoteShowsItIsTakenAsTheOrderWord() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(1, "SG_SWIFT_OUT", 135620, swiftCreditor(q, "SHA", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated())
                .andExpect(jsonPath("$.creditor.chargeBearer").value("SHAR"));
    }

    @Test
    void aSwiftOrderWithoutAPurposeOrWithAnIncompleteBeneficiaryIsRefusedWithTheFieldsToFix() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", "")).andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("PURPOSE_REQUIRED"));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"XXXX\"")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PURPOSE_NOT_ALLOWED"));
        String noBank = swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"").replace(",\n \"bank\":{\"bic\":\"CHASUS33\",\"localClearingCode\":\"021000021\"}", "")
                .replace("\"accountNumber\":\"123456789012\",", "");
        createOrder(1, "SG_SWIFT_OUT", 137620, noBank).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("BENEFICIARY_INCOMPLETE"))
                .andExpect(jsonPath("$.violations[*].field").value(org.hamcrest.Matchers.hasItems(
                        "creditor.beneficiary.accountNumber", "creditor.bank.bic")));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT payment_id FROM pay_fx_quote").query(String.class).optional()).isEmpty();
    }

    // ---- #338 the creditor is bound to a keyed digest and fixed after it -------------------------------------------------------

    private String refOf(String creditor) throws Exception {
        return json.readTree(creditor).path("creditorRef").asText();
    }

    @Test
    void aDigestThatDoesNotMatchWhatWasReceivedIsRefusedAndNothingIsStored() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        String c = swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"");
        String good = withRef(1, "SG_SWIFT_OUT", c);
        String tampered = good.replace("Jane Roe", "Jane Row");
        assertThat(tampered).isNotEqualTo(good);
        createOrder(1, "SG_SWIFT_OUT", 137620, tampered).andExpect(status().isUnprocessableEntity())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.code").value("CREDITOR_BINDING_MISMATCH"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT payment_id FROM pay_fx_quote").query(String.class).optional()).isEmpty();
    }

    @Test
    void aDigestUnderAKeyThisServiceDoesNotHoldIsRefusedWith503AndNothingIsStored() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        String good = withRef(1, "SG_SWIFT_OUT", swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\""));
        String unknownKid = good.replace("OVERSEAS1:" + com.horus.bap.commons.binding.CreditorBinding.kidOf(refOf(good)).orElseThrow() + ":", "OVERSEAS1:k9:");
        createOrder(1, "SG_SWIFT_OUT", 137620, unknownKid).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CREDITOR_BINDING_UNAVAILABLE"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
    }

    @Test
    void theDigestIsStoredAndNeverShownAndAnEditAfterItIsRefusedByTheDatabase() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        String res = createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        assertThat(res).doesNotContain("creditorRef", "OVERSEAS1:");
        assertThat(jdbc.sql("SELECT creditor->>'creditorRef' FROM pay_order WHERE payment_id = ?").param(pid(1)).query(String.class).single())
                .startsWith("OVERSEAS1:");
        String get = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/v2/payment-orders/" + pid(1)).with(service()))
                .andReturn().getResponse().getContentAsString();
        assertThat(get).doesNotContain("OVERSEAS1:");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE pay_order SET amount_minor = amount_minor + 1 WHERE payment_id = ?")
                .param(pid(1)).update()).hasMessageContaining("is fixed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql(
                "UPDATE pay_order SET creditor = jsonb_set(creditor, '{beneficiary,name}', '\"X\"') WHERE payment_id = ?")
                .param(pid(1)).update()).hasMessageContaining("is fixed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("UPDATE pay_fx_quote SET credit_minor = credit_minor + 1 WHERE quote_id = ?")
                .param(q).update()).hasMessageContaining("is fixed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql("DELETE FROM pay_fx_quote WHERE quote_id = ?")
                .param(q).update()).hasMessageContaining("is fixed");
    }

    @Test
    void aSealedBeneficiaryCopyCannotBeReplacedByAnotherValueButCanBeRemovedAtTheEndOfTheOrder() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated());
        // a sealed value of another order of the same tenant (a mule) opens under the same tenant seal, so it must be refused
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql(
                "UPDATE pay_order SET creditor = jsonb_set(creditor, '{beneficiary,accountNumberEnc}', '\"mule-sealed-value\"') WHERE payment_id = ?")
                .param(pid(1)).update()).hasMessageContaining("is fixed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.sql(
                "UPDATE pay_order SET creditor = jsonb_set(creditor, '{beneficiary,ibanEnc}', '\"mule-sealed-value\"') WHERE payment_id = ?")
                .param(pid(1)).update()).hasMessageContaining("is fixed");
        // removal for data minimisation still works, by delete and by null
        assertThat(jdbc.sql("UPDATE pay_order SET creditor = creditor #- '{beneficiary,accountNumberEnc}' #- '{beneficiary,nameEnc}' #- '{beneficiary,addressEnc}' WHERE payment_id = ?")
                .param(pid(1)).update()).isEqualTo(1);
        assertThat(jdbc.sql("UPDATE pay_order SET creditor = jsonb_set(creditor, '{beneficiary,ibanEnc}', 'null'::jsonb, false) WHERE payment_id = ?")
                .param(pid(1)).update()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT creditor->>'creditorRef' FROM pay_order WHERE payment_id = ?").param(pid(1)).query(String.class).single())
                .startsWith("OVERSEAS1:");
    }

    // ---- #333 the quote is single-use, bound and expires --------------------------------------------------------------------

    @Test
    void aQuoteIsUsedByOneOrderOnlyAndByTheCustomerItWasGivenTo() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated());
        createOrder(2, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_USED"));
        createOrder(3, "SG_SWIFT_OUT", 137620, swiftCreditor("fxq-unknown", "DEBT", ",\"purposeCode\":\"SUPP\""))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("FX_QUOTE_UNKNOWN"));

        // a quote for one amount is not used for another
        String other = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        String bigger = swiftCreditor(other, "DEBT", ",\"purposeCode\":\"SUPP\"").replace("100000", "200000");
        createOrder(4, "SG_SWIFT_OUT", 137620, bigger).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_MISMATCH"));
    }

    @Test
    void anExpiredQuoteRefusesTheOrderAndALateConfirmationSendsNothing() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q1 = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        jdbc.sql("UPDATE pay_fx_quote SET expires_at = now() - interval '1 second' WHERE quote_id = ?").param(q1).update();
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q1, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FX_QUOTE_EXPIRED"));

        // a new quote is taken, the order is made and authorised, then the rate lapses before the payment is sent
        String q2 = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(2, "SG_SWIFT_OUT", 137620, swiftCreditor(q2, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated());
        authorise(2, "Jane Roe");
        lapse(q2);
        call(2, ":submit-to-hub", "s2", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.reasonCode").value("FX_QUOTE_EXPIRED"));
        verify(hub, never()).submit(anyString(), any());
    }

    // ---- #334 PayNow cross-border -------------------------------------------------------------------------------------------

    private String resolveIndianMobile() throws Exception {
        when(hub.lookupProxy("bank-a", "FOREIGN_MOBILE", INDIA_MOBILE)).thenReturn(new ProxyFound("HUB-PXL-IN", "R**** K*****", "HDFCINBB",
                Instant.now().plus(10, ChronoUnit.MINUTES)));
        String body = mvc.perform(post("/api/v1/proxy-lookups").with(service()).header("Idempotency-Key", "r1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"partyId\":\"C-1001\",\"method\":\"XB_PROXY\",\"value\":\"%s\"}".formatted(INDIA_MOBILE)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(body).get("lookupId").asText();
    }

    private static String paynowCreditor(String quoteId, String lookupId) {
        return """
                {"kind":"OVERSEAS","route":"PAYNOW_XB","country":"IN","fxQuoteRef":"%s",
                 "creditAmount":{"currency":"INR","amountMinor":2000000},
                 "beneficiary":{"name":"R**** K*****","proxy":{"method":"XB_PROXY","value":"%s","proxyLookupId":"%s"}}}"""
                .formatted(quoteId, INDIA_MOBILE, lookupId);
    }

    @Test
    void satishPaysAnIndianMobileNumberAfterTheNameCheckAndTheHubGetsTheLookupNotTheNumberHeTyped() throws Exception {
        String lookup = resolveIndianMobile();
        hubQuotes("XB_PAYNOW", "INR", 2_000_000, 32_199, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_XB_PAYNOW", "IN", "INR", 2_000_000).andExpect(status().isOk()));

        String created = createOrder(1, "SG_XB_PAYNOW", 32_249, paynowCreditor(q, lookup)).andExpect(status().isCreated())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.creditor.beneficiary.proxy.value").value("*********3210"))
                .andReturn().getResponse().getContentAsString();
        assertThat(created).doesNotContain(INDIA_MOBILE, "HDFCINBB");
        mvc.perform(post("/api/v1/proxy-lookups/" + lookup + ":confirm").with(service()).header("Idempotency-Key", "k1")).andExpect(status().isOk());
        authorise(1, "R**** K*****");
        sendAccepted();
        call(1, ":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROUTED"));
        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().serviceLevel()).isEqualTo("XB_PAYNOW");
        assertThat(sent.getValue().proxyLookupId()).isEqualTo("HUB-PXL-IN");
        assertThat(sent.getValue().amount()).isEqualTo(Money.ofMinor("INR", 2_000_000));
        assertThat(sent.getValue().overseas().chargeBearer()).isEqualTo("SHAR");
    }

    /** The rate is fresh, the name check cannot be used: the order ends and gives its limit back, it does not wait for ever. */
    private void endsUnsent(int n) throws Exception {
        call(n, ":submit-to-hub", "s" + n, null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.reasonCode").value("PROXY_LOOKUP_EXPIRED"));
        call(n, ":submit-to-hub", "s" + n + "-again", null).andExpect(status().is4xxClientError());
        verify(hub, never()).submit(anyString(), any());
    }

    private String indianOrder(int n) throws Exception {
        String lookup = resolveIndianMobile();
        hubQuotes("XB_PAYNOW", "INR", 2_000_000, 32_199, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_XB_PAYNOW", "IN", "INR", 2_000_000).andExpect(status().isOk()));
        createOrder(n, "SG_XB_PAYNOW", 32_249, paynowCreditor(q, lookup)).andExpect(status().isCreated());
        return lookup;
    }

    private void confirmName(String lookup) throws Exception {
        mvc.perform(post("/api/v1/proxy-lookups/" + lookup + ":confirm").with(service()).header("Idempotency-Key", "k1")).andExpect(status().isOk());
    }

    @Test
    void aPayNowOrderAbroadWhoseNameCheckWasNeverConfirmedEndsUnsent() throws Exception {
        indianOrder(1);
        authorise(1, "R**** K*****");
        endsUnsent(1);
    }

    @Test
    void aPayNowOrderAbroadWhosePayeeChangedEndsUnsent() throws Exception {
        confirmName(indianOrder(1));
        authorise(1, "R**** K*****");
        when(hub.lookupProxy("bank-a", "FOREIGN_MOBILE", INDIA_MOBILE)).thenReturn(new ProxyFound("HUB-PXL-2", "A**** S*****", "HDFCINBB",
                Instant.now().plus(10, ChronoUnit.MINUTES)));
        endsUnsent(1);
    }

    @Test
    void aPayNowOrderWithoutTheNameCheckOrWithAnotherCountrysLookupIsRefused() throws Exception {
        String lookup = resolveIndianMobile();
        hubQuotes("XB_PAYNOW", "MYR", 10_000, 3_000, Instant.now().plusSeconds(60));
        String my = quoteId(quote("SG_XB_PAYNOW", "MY", "MYR", 10_000));
        // the lookup is of a bank in India, the order says Malaysia
        createOrder(1, "SG_XB_PAYNOW", 3_050, paynowCreditor(my, lookup).replace("\"IN\"", "\"MY\"").replace("INR", "MYR").replace("2000000", "10000"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("PROXY_LOOKUP_MISMATCH"));
        String noLookup = paynowCreditor(my, lookup).replace(",\"proxyLookupId\":\"" + lookup + "\"", "");
        createOrder(2, "SG_XB_PAYNOW", 3_050, noLookup.replace("\"IN\"", "\"MY\"").replace("INR", "MYR").replace("2000000", "10000"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("NAME_CHECK_REQUIRED"));
    }

    // ---- #336 tracking ------------------------------------------------------------------------------------------------------

    private String trackedEvent(String id, String step, int sequence, String agent, int pay) {
        return """
                {"specversion":"1.0","id":"%s","source":"payment-hub-acl","type":"payment-hub.payment.tracked.v1","tenantid":"bank-a",
                 "data":{"paymentId":"%s","endToEndId":"E2E","uetr":"7c9e6679-7425-40de-944b-e07fc1f90a01","step":"%s","sequence":%d,
                         "trackedAt":"%s","hubMessageId":"MSG-%s"%s}}""".formatted(id, pid(pay), step, sequence, Instant.now(), id,
                agent == null ? "" : ",\"agent\":{\"bic\":\"CHASUS33\",\"name\":\"" + agent + "\"}");
    }

    private void sentSwiftOrder(int n) throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(n, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated());
        authorise(n, "Jane Roe");
        sendAccepted();
        call(n, ":submit-to-hub", "s" + n, null).andExpect(status().isOk());
    }

    @Test
    void theStepsOfAPaymentArriveOverDaysOnceAndOnlyForwardAndTheCustomerReadsOnlyTheirOwn() throws Exception {
        sentSwiftOrder(1);
        HubEventConsumer consumer = new HubEventConsumer(orders, null, tracking, json);
        assertThat(consumer.handle(trackedEvent("e1", "SENT", 1, "Horus Bank", 1))).isTrue();
        assertThat(consumer.handle(trackedEvent("e1", "SENT", 1, "Horus Bank", 1))).as("the same event twice").isFalse();
        assertThat(consumer.handle(trackedEvent("e3", "CREDITED", 4, "Chase", 1))).isTrue();
        assertThat(consumer.handle(trackedEvent("e2", "AT_INTERMEDIARY", 3, "Citi", 1))).as("a step that arrives late").isFalse();
        // a word the bank does not list becomes the neutral step and keeps no agent
        assertThat(consumer.handle(trackedEvent("e9", "COMPLIANCE_REVIEW", 2, "Someone", 1))).as("below the credited step").isFalse();

        mvc.perform(get("/api/v2/payment-orders/" + pid(1) + "/tracking").with(customer("C-1001")))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.steps.length()").value(2)).andExpect(jsonPath("$.steps[0].step").value("SENT"))
                .andExpect(jsonPath("$.steps[1].title").value("Credited")).andExpect(jsonPath("$.steps[1].agentName").value("Chase"))
                .andExpect(jsonPath("$.late").value(false));
        // another customer, and another tenant, find nothing
        mvc.perform(get("/api/v2/payment-orders/" + pid(1) + "/tracking").param("partyId", "C-1001").with(customer("C-2002")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v2/payment-orders/" + pid(1) + "/tracking").with(customer("C-1001", "bank-b")))
                .andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT count(*) FROM pay_outbox WHERE event_type = 'payments.order.tracked.v1'").query(Long.class).single())
                .isEqualTo(2L);
    }

    @Test
    void anUnknownHubStepShowsAsInProgressWithNoAgent() throws Exception {
        sentSwiftOrder(1);
        HubEventConsumer consumer = new HubEventConsumer(orders, null, tracking, json);
        assertThat(consumer.handle(trackedEvent("e1", "COMPLIANCE_REVIEW", 2, "Someone", 1))).isTrue();
        String body = mvc.perform(get("/api/v2/payment-orders/" + pid(1) + "/tracking").with(customer("C-1001")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.steps[0].step").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.steps[0].agentName").doesNotExist()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("COMPLIANCE", "Someone");
    }

    @Test
    void aSwiftPaymentPastItsDeadlineGoesToRepairAndTheCustomerIsToldWeAreLookingIntoIt() throws Exception {
        sentSwiftOrder(1);
        sentSwiftOrder(2);
        // payment 1 was sent fifteen days ago (the deadline is five working days); payment 2 just now
        jdbc.sql("UPDATE pay_order SET submitted_at = now() - interval '15 days' WHERE payment_id = ?").param(pid(1)).update();

        assertThat(tracking.sweepOverdue(50)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(pid(1)).query(String.class).single()).isEqualTo("UNKNOWN");
        assertThat(jdbc.sql("SELECT status FROM pay_order WHERE payment_id = ?").param(pid(2)).query(String.class).single()).isNotEqualTo("UNKNOWN");
        assertThat(tracking.sweepOverdue(50)).as("repeating the sweep moves nothing").isZero();

        String body = mvc.perform(get("/api/v2/payment-orders/" + pid(1) + "/tracking").with(customer("C-1001")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.late").value(true))
                .andExpect(jsonPath("$.lateNotice.title").value("We are looking into it")).andReturn().getResponse().getContentAsString();
        assertThat(body.toLowerCase()).doesNotContain("repair", "unknown");
    }

    // ---- review fixes of #522 ------------------------------------------------------------------------------------------------

    private long holdSeconds(String quoteId) {
        return jdbc.sql("SELECT extract(epoch FROM expires_at - quoted_at)::bigint FROM pay_fx_quote WHERE quote_id = ?").param(quoteId)
                .query(Long.class).single();
    }

    @Test
    void theHoldOfAQuoteIsPerRouteSwiftGetsTwoMinutesPayNowOneAndTheHubCannotKeepItLonger() throws Exception {
        // a hub that would keep every quote five minutes: the bank's route hold wins (D-133)
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(300));
        assertThat(holdSeconds(quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000).andExpect(status().isOk())))).isEqualTo(120L);
        hubQuotes("XB_PAYNOW", "INR", 2_000_000, 32_199, Instant.now().plusSeconds(300));
        assertThat(holdSeconds(quoteId(quote("SG_XB_PAYNOW", "IN", "INR", 2_000_000).andExpect(status().isOk())))).isEqualTo(60L);
        // a hub that holds it for less keeps its own shorter figure
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(30));
        assertThat(holdSeconds(quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000)))).isBetween(29L, 31L);
    }

    @Test
    void aHubFeeThatIsNotTheBanksFeeInForceIsNotShownToTheCustomer() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60), 4000); // the bank's table says OUR 35.00
        quote("SG_SWIFT_OUT", "US", "USD", 100000).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("HUB_UNAVAILABLE"));
        assertThat(jdbc.sql("SELECT count(*) FROM pay_fx_quote").query(Long.class).single()).isZero();
    }

    /** D-154 (#691): the purposes of each country, in the order the bank configures them; the countries come by name, as the contract says. */
    @Test
    void eachCorridorOffersItsOwnPurposesInTheConfiguredOrderAndAPurposeOfAnotherCorridorIsRefused() throws Exception {
        String swift = "$.data[?(@.country=='%s')].routes[?(@.route=='SWIFT')].purposes[*].label";
        mvc.perform(get("/api/v2/overseas/corridors").with(customer("C-1001"))).andExpect(status().isOk()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.data[*].name").value(org.hamcrest.Matchers.contains("India", "Malaysia", "Thailand", "United Kingdom",
                        "United States")))
                .andExpect(jsonPath(swift.formatted("US")).value(org.hamcrest.Matchers.contains("Family support", "Education fees",
                        "Purchase of goods", "Services", "Rent", "Supplier payment", "Salary", "Other")))
                .andExpect(jsonPath(swift.formatted("GB")).value(org.hamcrest.Matchers.contains("Family support", "Education fees",
                        "Purchase of goods", "Services", "Rent", "Tax payment", "Loan repayment", "Supplier payment", "Other")))
                .andExpect(jsonPath(swift.formatted("IN")).value(org.hamcrest.Matchers.contains("Family support", "Education fees",
                        "Medical treatment", "Purchase of goods", "Charity or donation", "Other")));
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        // TAXS (tax payment) is offered to the United Kingdom only
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"TAXS\"")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("PURPOSE_NOT_ALLOWED"));
        // ALMY (family support) is the payment the demo makes to the United States
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"ALMY\"")).andExpect(status().isCreated());
    }

    @Test
    void anAbaRoutingNumberIsCheckedForTheUsAndAnIfscForIndia() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        String purpose = ",\"purposeCode\":\"SUPP\"";
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", purpose).replace("021000021", "021000022"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("BENEFICIARY_INCOMPLETE"))
                .andExpect(jsonPath("$.violations[0].field").value("creditor.bank.localClearingCode"));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", purpose).replace(",\"localClearingCode\":\"021000021\"", ""))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.violations[0].code").value("REQUIRED"));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", purpose)).andExpect(status().isCreated());

        // India over SWIFT: an IFSC is four letters, a zero and six characters
        hubQuotes("SWIFT", "INR", 5_000_000, 80_500, Instant.now().plusSeconds(60));
        String in = quoteId(quote("SG_SWIFT_OUT", "IN", "INR", 5_000_000));
        String india = """
                {"kind":"OVERSEAS","route":"SWIFT","country":"IN","fxQuoteRef":"%s","chargeBearer":"SHAR","purposeCode":"EDUC",
                 "creditAmount":{"currency":"INR","amountMinor":5000000},
                 "beneficiary":{"name":"Asha Rao","accountNumber":"50100123456789","address":{"townName":"Pune","country":"IN"}},
                 "bank":{"bic":"HDFCINBB","localClearingCode":"%s"}}""";
        createOrder(2, "SG_SWIFT_OUT", 82_000, india.formatted(in, "HDFC1234567")).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.violations[0].field").value("creditor.bank.localClearingCode"));
        createOrder(2, "SG_SWIFT_OUT", 82_000, india.formatted(in, "HDFC0001234")).andExpect(status().isCreated());
    }

    @Test
    void theSwiftBeneficiaryIsSealedAtRestMaskedInEveryReplyAndOpenedOnlyForTheHub() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        String created = createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\""))
                .andExpect(status().isCreated()).andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.creditor.beneficiary.name").value("J*** R**")).andReturn().getResponse().getContentAsString();
        assertThat(created).doesNotContain("Jane", "Roe", "123456789012", "New York", "Enc\"", "Key\"");
        String stored = jdbc.sql("SELECT creditor::text FROM pay_order WHERE payment_id = ?").param(pid(1)).query(String.class).single();
        assertThat(stored).doesNotContain("Jane", "Roe", "123456789012", "New York").contains("nameEnc", "accountNumberEnc", "addressEnc");

        authorise(1, "Jane Roe");
        sendAccepted();
        call(1, ":submit-to-hub", "s1", null).andExpect(status().isOk());
        ArgumentCaptor<Instruction> sent = ArgumentCaptor.forClass(Instruction.class);
        verify(hub).submit(eq("bank-a"), sent.capture());
        assertThat(sent.getValue().creditorName()).isEqualTo("Jane Roe");
        assertThat(sent.getValue().creditorAccountNumber()).isEqualTo("123456789012");
        assertThat(sent.getValue().creditorBankCode()).as("the routing number goes ahead of the BIC").isEqualTo("021000021");
        assertThat(sent.getValue().overseas().address()).containsEntry("townName", "New York");
    }

    @Test
    void theSealedBeneficiaryIsDroppedWhenTheOrderEndsAndTheMaskedCopyStays() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"")).andExpect(status().isCreated());
        authorise(1, "Jane Roe");
        lapse(q);
        call(1, ":submit-to-hub", "s1", null).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));
        String stored = jdbc.sql("SELECT creditor::text FROM pay_order WHERE payment_id = ?").param(pid(1)).query(String.class).single();
        assertThat(stored).doesNotContain("nameEnc", "accountNumberEnc", "addressEnc").contains("J*** R**", "accountNumberKey");
    }

    @Test
    void aFractionalCreditAmountIsRefusedNotCutOff() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        for (String bad : new String[] {"100000.5", "100000.0", "1e5"}) {
            createOrder(1, "SG_SWIFT_OUT", 137620, swiftCreditor(q, "DEBT", ",\"purposeCode\":\"SUPP\"").replace("\"amountMinor\":100000",
                    "\"amountMinor\":" + bad)).andExpect(status().isUnprocessableEntity())
                    .andExpect(jsonPath("$.violations[0].field").value("creditor.creditAmount.amountMinor"));
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_order").query(Long.class).single()).isZero();
    }

    @Test
    void theCustomerIsTheTokensAndAPartyInTheRequestIsNotRead() throws Exception {
        hubQuotes("SWIFT", "USD", 100000, 134120, Instant.now().plusSeconds(60));
        // C-2002 asks for a quote on C-1001's account and names C-1001 in the body: the token is C-2002's, so the account is not theirs
        mvc.perform(post("/api/v2/fx-quotes").with(customer("C-2002")).contentType(MediaType.APPLICATION_JSON).content(
                        """
                        {"partyId":"C-1001","paymentType":"SG_SWIFT_OUT","debtorAccount":{"accountId":"%s"},"country":"US",
                         "creditAmount":{"currency":"USD","amountMinor":100000}}""".formatted(ACC)))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("ACCOUNT_NOT_FOUND"));
        // a token with no customer is refused
        mvc.perform(post("/api/v2/fx-quotes").with(service()).contentType(MediaType.APPLICATION_JSON).content(
                        """
                        {"paymentType":"SG_SWIFT_OUT","debtorAccount":{"accountId":"%s"},"country":"US",
                         "creditAmount":{"currency":"USD","amountMinor":100000}}""".formatted(ACC)))
                .andExpect(status().isForbidden());
        // a quote is held by the token's customer
        String q = quoteId(quote("SG_SWIFT_OUT", "US", "USD", 100000));
        assertThat(jdbc.sql("SELECT party_id FROM pay_fx_quote WHERE quote_id = ?").param(q).query(String.class).single()).isEqualTo("C-1001");
    }

    @Test
    void twentyFiveQuotesAskedAtOnceStoreNoMoreThanTheCeiling() throws Exception {
        hubQuotes("XB_PAYNOW", "INR", 2_000_000, 32_199, Instant.now().plusSeconds(60));
        var pool = java.util.concurrent.Executors.newFixedThreadPool(25);
        try {
            List<java.util.concurrent.Future<Integer>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 25; i++) {
                results.add(pool.submit(() -> quote("SG_XB_PAYNOW", "IN", "INR", 2_000_000).andReturn().getResponse().getStatus()));
            }
            int ok = 0;
            int limited = 0;
            for (var r : results) {
                int code = r.get();
                ok += code == 200 ? 1 : 0;
                limited += code == 429 ? 1 : 0;
            }
            assertThat(ok).isEqualTo(20);
            assertThat(limited).isEqualTo(5);
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.sql("SELECT count(*) FROM pay_fx_quote WHERE party_id = 'C-1001'").query(Long.class).single()).isEqualTo(20L);
    }

    /** Time passing on a bound quote: the wall that stops edits is lifted for the test only, to stand in for the clock. */
    private void lapse(String quote) {
        jdbc.sql("ALTER TABLE pay_fx_quote DISABLE TRIGGER pay_fx_quote_fixed").update();
        try {
            jdbc.sql("UPDATE pay_fx_quote SET expires_at = now() - interval '1 second' WHERE quote_id = ?").param(quote).update();
        } finally {
            jdbc.sql("ALTER TABLE pay_fx_quote ENABLE TRIGGER pay_fx_quote_fixed").update();
        }
    }
}
