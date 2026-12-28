package com.horus.bap.payments;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * #303, rule card pay-duplicate-check. Satish (C-1001) pays Ben Lim S$250.00 by PayNow from his everyday account, then does it again:
 * the repeat inside the window is found, and only his own earlier payment, in his tenant and from the same account, is ever shown.
 * Rows are written straight into the order table so each case controls its own time and state.
 */
@SpringBootTest(properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
@AutoConfigureMockMvc
class DuplicateCheckApiTest {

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
    static final String EVERYDAY = "100-200001-1";
    static final String SAVINGS = "100-200002-9";
    static final String NOW_ID = "pmt_01JD0000000000000000000NOW";
    static final String EARLIER_ID = "pmt_01JD00000000000000000EARL1";
    
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @BeforeEach
    void clean() {
        jdbc.sql("TRUNCATE pay_order, pay_proxy_lookup").update();
    }

    static RequestPostProcessor service(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.duplicate-check"));
    }

    /** One order row. {@code creditor} is the stored creditor JSON; {@code key} is the creditor_account_id the service derives. */
    private void order(String id, String tenant, String party, String debtor, String type, long minor, String status, Instant at,
                       String creditor, String key, String displayName) {
        jdbc.sql("""
                INSERT INTO pay_order (tenant_id, payment_id, payment_type, party_id, debtor_account_id, creditor_account_id, amount_minor,
                    currency, uetr, status, business_date, created_at, updated_at, api_version, creditor, creditor_display_name)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'SGD', ?, ?, current_date, ?, ?, 2, ?::jsonb, ?)""")
                .params(tenant, id, type, party, debtor, key, minor, "7c9e6679-7425-40de-944b-e07fc1f90ae7", status,
                        Timestamp.from(at), Timestamp.from(at), creditor, displayName)
                .update();
    }

    private static String benLim() {
        return "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Ben Lim\"}";
    }

    private void benLimToday(String id, String party, String debtor, long minor, String status, Instant at) {
        order(id, "bank-a", party, debtor, "SG_FAST_ACCOUNT", minor, status, at, benLim(), "0123456789", "Ben Lim");
    }

    private ResultActions check(String tenant, String paymentId) throws Exception {
        return mvc.perform(get("/api/v2/payment-orders/" + paymentId + "/duplicate").with(service(tenant)))
                .andExpect(openApi().isValid(SPEC));
    }

    private void thisPayment() {
        benLimToday(NOW_ID, "C-1001", EVERYDAY, 25_000, "VALIDATED", Instant.now());
    }

    @Test
    void s250ToBenLimFourMinutesAfterTheSameIsFlaggedWithOnlyTheCustomersOwnSummary() throws Exception {
        benLimToday(EARLIER_ID, "C-1001", EVERYDAY, 25_000, "SETTLED", Instant.now().minus(4, ChronoUnit.MINUTES));
        thisPayment();

        String body = check("bank-a", NOW_ID).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.earlier.paymentId").value(EARLIER_ID))
                .andExpect(jsonPath("$.earlier.amount.amountMinor").value(25_000))
                .andExpect(jsonPath("$.earlier.amount.currency").value("SGD"))
                .andExpect(jsonPath("$.earlier.payeeNameMasked").value("Ben L***")).andReturn().getResponse().getContentAsString();
        // D-099: the account number and the full name never leave the service.
        assertThat(body).doesNotContain("0123456789").doesNotContain("Ben Lim").doesNotContain("DBSSSGSG");
    }

    /** #723: a biller is a company of the bank's list, so the warning names it in full, from the name kept with the bill. */
    @Test
    void theSameBillAgainNamesTheBillerInFull() throws Exception {
        String bill = "{\"kind\":\"BILLER\",\"billerCode\":\"SP-SERVICES\",\"name\":\"SP Services\"}";
        order(EARLIER_ID, "bank-a", "C-1001", EVERYDAY, "SG_BILL", 25_000, "SETTLED", Instant.now().minus(4, ChronoUnit.MINUTES), bill, "SP-SERVICES", "Typed Name");
        order(NOW_ID, "bank-a", "C-1001", EVERYDAY, "SG_BILL", 25_000, "VALIDATED", Instant.now(), bill, "SP-SERVICES", null);

        check("bank-a", NOW_ID).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.earlier.payeeNameMasked").value("SP Services"));
    }

    @Test
    void theSamePaymentElevenMinutesLaterIsOutsideTheConfiguredWindowOfTenMinutes() throws Exception {
        benLimToday(EARLIER_ID, "C-1001", EVERYDAY, 25_000, "SETTLED", Instant.now().minus(11, ChronoUnit.MINUTES));
        thisPayment();

        check("bank-a", NOW_ID).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(false))
                .andExpect(jsonPath("$.earlier").doesNotExist());
    }

    @Test
    void anotherCustomersPaymentToTheSamePayeeIsNeverMatchedOrShown() throws Exception {
        benLimToday(EARLIER_ID, "C-1002", EVERYDAY, 25_000, "SETTLED", Instant.now().minus(2, ChronoUnit.MINUTES));
        thisPayment();

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void anotherTenantsPaymentIsNeverMatchedAndAnotherTenantCannotAskAboutTheOrder() throws Exception {
        order(EARLIER_ID, "bank-b", "C-1001", EVERYDAY, "SG_FAST_ACCOUNT", 25_000, "SETTLED", Instant.now().minus(2, ChronoUnit.MINUTES),
                benLim(), "0123456789", "Ben Lim");
        thisPayment();

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(false));
        check("bank-b", NOW_ID).andExpect(status().isNotFound());
    }

    @Test
    void aPaymentFromAnotherAccountOfTheSameCustomerIsNotARepeat() throws Exception {
        benLimToday(EARLIER_ID, "C-1001", SAVINGS, 25_000, "SETTLED", Instant.now().minus(2, ChronoUnit.MINUTES));
        thisPayment();

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void anotherAmountAnotherTypeOrAnotherPayeeIsNotARepeat() throws Exception {
        benLimToday("pmt_01JD0000000000000000000AM1", "C-1001", EVERYDAY, 25_001, "SETTLED", Instant.now().minus(2, ChronoUnit.MINUTES));
        order("pmt_01JD0000000000000000000TY1", "bank-a", "C-1001", EVERYDAY, "SG_BILL", 25_000, "SETTLED",
                Instant.now().minus(2, ChronoUnit.MINUTES), benLim(), "0123456789", "Ben Lim");
        order("pmt_01JD0000000000000000000PY1", "bank-a", "C-1001", EVERYDAY, "SG_FAST_ACCOUNT", 25_000, "SETTLED",
                Instant.now().minus(2, ChronoUnit.MINUTES),
                "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456780\",\"bankCode\":\"DBSSSGSG\",\"name\":\"Ben Lim\"}", "0123456780", "Ben Lim");
        // Same account number at another bank is another payee.
        order("pmt_01JD0000000000000000000BK1", "bank-a", "C-1001", EVERYDAY, "SG_FAST_ACCOUNT", 25_000, "SETTLED",
                Instant.now().minus(2, ChronoUnit.MINUTES),
                "{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\",\"bankCode\":\"OCBCSGSG\",\"name\":\"Ben Lim\"}", "0123456789", "Ben Lim");
        thisPayment();

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void anEarlierOrderThatNeverMovedMoneyOrIsStillWaitingDoesNotCount() throws Exception {
        int n = 0;
        for (String state : new String[] {"PENDING_AUTH", "REJECTED", "EXPIRED", "BLOCKED", "FAILED"}) {
            benLimToday("pmt_01JD00000000000000000000S" + n++, "C-1001", EVERYDAY, 25_000, state, Instant.now().minus(2, ChronoUnit.MINUTES));
        }
        thisPayment();

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(false));
    }

    @Test
    void anEarlierOrderThatIsOnItsWayCountsAndTheOrderNeverMatchesItself() throws Exception {
        thisPayment();
        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(false));

        benLimToday(EARLIER_ID, "C-1001", EVERYDAY, 25_000, "SENT", Instant.now().minus(1, ChronoUnit.MINUTES));
        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(true));
    }

    /** PayNow: each payment has its own lookup id, so the payee is the proxy value the lookup resolved, not the lookup id or the masked value. */
    @Test
    void payNowToTheSameMobileNumberIsARepeatEvenThoughEachPaymentHasItsOwnLookup() throws Exception {
        lookup("lkp_A", "MOBILE", "+6591230001");
        lookup("lkp_B", "MOBILE", "+6591230001");
        lookup("lkp_C", "MOBILE", "+6598760001");
        proxyOrder(EARLIER_ID, "lkp_A", Instant.now().minus(4, ChronoUnit.MINUTES));
        proxyOrder(NOW_ID, "lkp_B", Instant.now());
        proxyOrder("pmt_01JD00000000000000000OTHER", "lkp_C", Instant.now());

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(true)).andExpect(jsonPath("$.earlier.payeeNameMasked").value("Ben L***"));
        // Another mobile number whose masked form is the same ("+65****0001") is another payee.
        check("bank-a", "pmt_01JD00000000000000000OTHER").andExpect(jsonPath("$.duplicate").value(false));
    }

    /** Two identical payments sent at once with different keys: the later one finds the earlier one while it is only VALIDATED. */
    @Test
    void anEarlierOrderHeldForAReviewCountsAndTheAnswerSaysNothingOfWhy() throws Exception {
        benLimToday(EARLIER_ID, "C-1001", EVERYDAY, 25_000, "PENDING_REVIEW", Instant.now().minus(2, ChronoUnit.MINUTES));
        thisPayment();

        String body = check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(true)).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("PENDING_REVIEW").doesNotContainIgnoringCase("review");
    }

    @Test
    void anEarlierOrderStillOnlyValidatedCountsSoTwoIdenticalPaymentsAtOnceAreNotBothLetThrough() throws Exception {
        benLimToday(EARLIER_ID, "C-1001", EVERYDAY, 25_000, "VALIDATED", Instant.now().minus(1, ChronoUnit.SECONDS));
        thisPayment();

        check("bank-a", NOW_ID).andExpect(jsonPath("$.duplicate").value(true)).andExpect(jsonPath("$.earlier.paymentId").value(EARLIER_ID));
        // The earlier one does not see the later one, so exactly one of the two is held.
        check("bank-a", EARLIER_ID).andExpect(jsonPath("$.duplicate").value(false));
    }

    /** Two identical payments sent at once with different keys: checked in parallel, exactly one is held. */
    @Test
    void twoIdenticalPaymentsCheckedAtTheSameTimeHoldExactlyOne() throws Exception {
        String a = "pmt_01JD0000000000000000000PA1";
        String b = "pmt_01JD0000000000000000000PA2";
        Instant at = Instant.now();
        benLimToday(a, "C-1001", EVERYDAY, 25_000, "INITIATED", at);
        benLimToday(b, "C-1001", EVERYDAY, 25_000, "INITIATED", at); // same millisecond: the payment id breaks the tie
        for (int round = 0; round < 20; round++) {
            var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
            try {
                var start = new java.util.concurrent.CountDownLatch(1);
                var fa = pool.submit(() -> { start.await(); return flagged(a); });
                var fb = pool.submit(() -> { start.await(); return flagged(b); });
                start.countDown();
                assertThat(List.of(fa.get(), fb.get())).as("round " + round).containsExactlyInAnyOrder(true, false);
            } finally {
                pool.shutdownNow();
            }
        }
    }

    private boolean flagged(String id) throws Exception {
        return mvc.perform(get("/api/v2/payment-orders/" + id + "/duplicate").with(service("bank-a"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString().contains("\"duplicate\":true");
    }

    /** #303 review: the endpoint serves service tokens only, so customer A cannot ask about customer B's payment, nor their own. */
    @Test
    void aCustomerTokenCannotQueryAnyPaymentNotEvenAnotherCustomers() throws Exception {
        benLimToday(EARLIER_ID, "C-1002", EVERYDAY, 25_000, "SETTLED", Instant.now().minus(2, ChronoUnit.MINUTES));
        benLimToday(NOW_ID, "C-1002", EVERYDAY, 25_000, "VALIDATED", Instant.now());
        var customerA = jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001"))
                .authorities(new SimpleGrantedAuthority("SCOPE_payments:read"), new SimpleGrantedAuthority("SCOPE_svc:payments.write"));

        mvc.perform(get("/api/v2/payment-orders/" + NOW_ID + "/duplicate").with(customerA)).andExpect(status().isForbidden());
        mvc.perform(get("/api/v2/payment-orders/" + NOW_ID + "/duplicate").with(jwt().jwt(j -> j.claim("tenant_id", "bank-a"))))
                .andExpect(status().isForbidden());
    }

    /** payments-bff-svc holds svc:payments.read and svc:payments.write but not the dedicated scope. */
    @Test
    void aBffServiceTokenWithOnlyTheGeneralPaymentsScopesIsRefused() throws Exception {
        thisPayment();
        var bff = jwt().jwt(j -> j.claim("tenant_id", "bank-a")).authorities(new SimpleGrantedAuthority("SCOPE_svc:payments.read"),
                new SimpleGrantedAuthority("SCOPE_svc:payments.write"), new SimpleGrantedAuthority("SCOPE_svc:on-behalf"));
        mvc.perform(get("/api/v2/payment-orders/" + NOW_ID + "/duplicate").with(bff)).andExpect(status().isForbidden());
    }

    @Test
    void theCallerCannotChooseTheWindowAndAnUnknownOrderIs404() throws Exception {
        benLimToday(EARLIER_ID, "C-1001", EVERYDAY, 25_000, "SETTLED", Instant.now().minus(11, ChronoUnit.MINUTES));
        thisPayment();
        // A window in the query is ignored: the configured ten minutes apply.
        mvc.perform(get("/api/v2/payment-orders/" + NOW_ID + "/duplicate").param("windowSeconds", "86400").with(service("bank-a")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(false));
        check("bank-a", "pmt_01JD0000000000000000000NO1").andExpect(status().isNotFound());
    }

    private void lookup(String id, String type, String value) {
        jdbc.sql("""
                INSERT INTO pay_proxy_lookup (tenant_id, lookup_id, party_id, proxy_type, proxy_value, payee_name_masked, status, expires_at, created_at)
                VALUES ('bank-a', ?, 'C-1001', ?, ?, 'Ben L***', 'CONFIRMED', now() + interval '1 hour', now())""")
                .params(id, type, value).update();
    }

    private void proxyOrder(String id, String lookupId, Instant at) {
        order(id, "bank-a", "C-1001", EVERYDAY, "SG_P2P", 25_000, id.equals(NOW_ID) || id.endsWith("OTHER") ? "VALIDATED" : "SETTLED", at,
                "{\"kind\":\"PROXY\",\"method\":\"PAYNOW_MOBILE\",\"value\":\"+65****0001\",\"proxyLookupId\":\"" + lookupId
                        + "\",\"name\":\"Ben L***\"}", "PROXY:+65****0001", "Ben L***");
    }
}
