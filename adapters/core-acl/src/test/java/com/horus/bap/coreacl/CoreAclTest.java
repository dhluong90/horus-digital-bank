package com.horus.bap.coreacl;

import static com.atlassian.oai.validator.mockmvc.OpenApiValidationMatchers.openApi;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.horus.bap.commons.money.Money;
import com.horus.bap.coreacl.application.port.out.CoreBackend;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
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
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Holds and accounts against the {@code simulated} core, a real PostgreSQL and the {@code core-acl} contract. Each test
 * runs as its own tenant, so every test starts from the seeded accounts.
 */
@SpringBootTest(properties = {"acl.core.backend=simulated", "acl.core.simulated.control-enabled=true"})
@AutoConfigureMockMvc
@ActiveProfiles("simulator")
class CoreAclTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=core_acl");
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

    static final String SPEC = "../../libs/adapter-sdk/api/core-acl.yaml";
    static final String SATISH = "100-200001-1";   // SGD 5,000.00
    static final String SATISH_SAVINGS = "100-200002-9"; // SGD 10,000.00
    static final String ROHAN = "100-300001-5";    // SGD 300.00
    static final String RESTRICTED = "100-300004-9";

    @Autowired MockMvc mvc;
    @Autowired CoreBackend core;
    @Autowired JdbcClient jdbc;

    String tenant;
    String payment;

    @BeforeEach
    void freshBank() {
        tenant = "bank-" + UUID.randomUUID().toString().substring(0, 8);
        payment = "pmt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 26).toUpperCase();
    }

    static RequestPostProcessor payments(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:core-acl.write"),
                new SimpleGrantedAuthority("SCOPE_svc:core-acl.read"));
    }

    static RequestPostProcessor operator(String tenant) {
        return jwt().jwt(j -> j.claim("tenant_id", tenant)).authorities(new SimpleGrantedAuthority("SCOPE_svc:core-acl.simulate"));
    }

    static String hold(String account, long minor, String reference) {
        return """
                {"accountId":"%s","amount":{"currency":"SGD","amountMinor":%d},"reference":"%s","purpose":"PAYMENT",
                 "expiresAt":"2099-12-10T09:12:45Z"}""".formatted(account, minor, reference);
    }

    ResultActions place(String key, String body) throws Exception {
        return mvc.perform(post("/core/v1/holds").with(payments(tenant)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(SPEC));
    }

    ResultActions release(String key, String holdId) throws Exception {
        return mvc.perform(post("/core/v1/holds/" + holdId + ":release").with(payments(tenant)).header("Idempotency-Key", key))
                .andExpect(openApi().isValid(SPEC));
    }

    ResultActions holds(String reference) throws Exception {
        return mvc.perform(get("/core/v1/holds").param("reference", reference).with(payments(tenant)))
                .andExpect(status().isOk()).andExpect(openApi().isValid(SPEC));
    }

    void control(String path, String body) throws Exception {
        mvc.perform((path.endsWith("/mode") ? put(path) : post(path)).with(operator(tenant)).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().is2xxSuccessful());
    }

    static String holdId(ResultActions r) throws Exception {
        return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.holdId");
    }

    @Test
    void aHoldEarmarksAvailableBalanceAndAReplayReturnsTheSameHold() throws Exception {
        String key = payment + ":auth:hold:1";
        String id = holdId(place(key, hold(SATISH, 12500, payment)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.requestKey").value(key)));
        place(key, hold(SATISH, 12500, payment)).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")).andExpect(jsonPath("$.holdId").value(id));
        place(key, hold(SATISH, 99900, payment)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSE_MISMATCH"));
        mvc.perform(get("/core/v1/accounts/" + SATISH).with(payments(tenant))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.balance.amountMinor").value(500000))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(487500));
        holds(payment).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void theAccountReadNamesTheOwnerAndTheProductTheCoreKnows() throws Exception {
        mvc.perform(get("/core/v1/accounts/" + SATISH).with(payments(tenant))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC))
                .andExpect(jsonPath("$.customerId").value("C-1001"))
                .andExpect(jsonPath("$.holderName").value("Satish Kumar"))
                .andExpect(jsonPath("$.productCode").value("EVERYDAY"))
                .andExpect(jsonPath("$.currency").value("SGD"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        mvc.perform(get("/core/v1/accounts/100-999999-9").with(payments(tenant))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CORE_ACCOUNT_NOT_FOUND"));
    }

    @Test
    void everySeededAccountNamesItsOwnerAsTheCustomerSeedDoes() throws Exception {
        // The same owners as the customer service seed (services/customer db/seed, #393): payments refuses an account whose
        // core owner is not the paying customer, so a seeded account without its owner could never be paid from.
        java.util.Map<String, String> owners = java.util.Map.of(
                "100-200001-1", "C-1001", "100-200002-9", "C-1001",
                "100-300001-5", "C-1002", "100-300002-3", "C-1002",
                "100-300003-1", "C-1003", "100-300004-9", "C-1004");
        for (var e : owners.entrySet()) {
            mvc.perform(get("/core/v1/accounts/" + e.getKey()).with(payments(tenant))).andExpect(status().isOk())
                    .andExpect(openApi().isValid(SPEC))
                    .andExpect(jsonPath("$.accountId").value(e.getKey()))
                    .andExpect(jsonPath("$.customerId").value(e.getValue()));
        }
    }

    @Test
    void theCoreRefusesInsufficientFundsAndRestrictedAccountsAndTheRefusalIsReplayed() throws Exception {
        place("k-funds", hold(ROHAN, 50000, payment)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORE_INSUFFICIENT_FUNDS"));
        place("k-funds", hold(ROHAN, 50000, payment)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORE_INSUFFICIENT_FUNDS"));
        place("k-restricted", hold(RESTRICTED, 100, payment)).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CORE_ACCOUNT_RESTRICTED"));
        place("k-unknown", hold("999-999999-9", 100, payment)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("CORE_ACCOUNT_NOT_FOUND"));
        holds(payment).andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    void aTimeoutAfterApplyIsResolvedByResendingToACoreWithNativeIdempotency() throws Exception {
        control("/core/v1/simulator/next-place-timeout", "{\"when\":\"AFTER_APPLY\"}");
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isGatewayTimeout()).andExpect(jsonPath("$.code").value("CORE_TIMEOUT"));
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        holds(payment).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void anOldCoreIsNeverResentBlindTheHoldIsFoundByReference() throws Exception {
        control("/core/v1/simulator/mode", "{\"nativeIdempotency\":false}");
        control("/core/v1/simulator/next-place-timeout", "{\"when\":\"AFTER_APPLY\"}");
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isGatewayTimeout());
        String found = holdId(place("k1", hold(SATISH, 12500, payment)).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")));
        holds(payment).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].holdId").value(found));
    }

    @Test
    void aCrashAfterThePlaceIsLoggedNeverPlacesASecondHoldOnAnOldCore() throws Exception {
        control("/core/v1/simulator/mode", "{\"nativeIdempotency\":false}");
        // The ACL wrote PLACE and committed, the core placed the hold, and the ACL stopped before it wrote the answer.
        jdbc.sql("INSERT INTO cac_message_log (tenant_id, reference, idem_key, kind, detail) VALUES (?, ?, 'k1', 'PLACE', 'then a crash')")
                .params(tenant, payment).update();
        core.place(tenant, "k1", new PlaceHold(SATISH, Money.ofMinor("SGD", 12500), payment, "PAYMENT",
                Instant.parse("2099-12-10T09:12:45Z")));
        String found = holdId(place("k1", hold(SATISH, 12500, payment)).andExpect(status().isOk())
                .andExpect(header().string("Idempotency-Replayed", "true")));
        holds(payment).andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.data[0].holdId").value(found));
        mvc.perform(get("/core/v1/accounts/" + SATISH).with(payments(tenant)))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(487500)); // earmarked once, not twice
    }

    @Test
    void anOldCorePlacesAfterATimeoutBeforeApplyBecauseTheQueryFindsNothing() throws Exception {
        control("/core/v1/simulator/mode", "{\"nativeIdempotency\":false}");
        control("/core/v1/simulator/next-place-timeout", "{\"when\":\"BEFORE_APPLY\"}");
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isGatewayTimeout());
        holds(payment).andExpect(jsonPath("$.data.length()").value(0));
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isCreated());
        holds(payment).andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void releaseIsANoOpWhenAlreadyReleasedAndAConflictWhenConsumed() throws Exception {
        String first = holdId(place("k1", hold(SATISH, 12500, payment)).andExpect(status().isCreated()));
        release("r1", first).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"));
        release("r1", first).andExpect(status().isOk()).andExpect(header().string("Idempotency-Replayed", "true"));
        release("r2", first).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(header().string("Idempotency-Replayed", "false"));

        String other = "pmt_" + UUID.randomUUID().toString().replace("-", "").substring(0, 26).toUpperCase();
        String second = holdId(place("k2", hold(SATISH, 20000, other)).andExpect(status().isCreated()));
        mvc.perform(post("/core/v1/simulator/holds/" + second + ":consume").with(operator(tenant))).andExpect(status().isNoContent());
        release("r3", second).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("CORE_HOLD_STATE_CONFLICT"));
        release("r4", "HLD-999999").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("CORE_HOLD_NOT_FOUND"));
        mvc.perform(get("/core/v1/accounts/" + SATISH).with(payments(tenant)))
                .andExpect(jsonPath("$.balance.amountMinor").value(480000))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(480000));
    }

    @Test
    void aDownCoreAnswers503AndTheSameKeyMayBeRetried() throws Exception {
        control("/core/v1/simulator/mode", "{\"available\":false}");
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("CORE_UNAVAILABLE"));
        control("/core/v1/simulator/mode", "{\"available\":true}");
        place("k1", hold(SATISH, 12500, payment)).andExpect(status().isCreated());
    }

    @Test
    void anotherTenantSeesNeitherTheHoldNorItsEarmark() throws Exception {
        String id = holdId(place("k1", hold(SATISH, 12500, payment)).andExpect(status().isCreated()));
        mvc.perform(get("/core/v1/holds").param("reference", payment).with(payments("bank-other"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
        mvc.perform(post("/core/v1/holds/" + id + ":release").with(payments("bank-other")).header("Idempotency-Key", "x"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/core/v1/accounts/" + SATISH).with(payments("bank-other")))
                .andExpect(jsonPath("$.availableBalance.amountMinor").value(500000));
    }

    @Test
    void aPlaceWithoutKeyOrWithABadBodyIs422AndTheSimulatorNeedsItsScope() throws Exception {
        mvc.perform(post("/core/v1/holds").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON).content(hold(SATISH, 1, payment)))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/core/v1/holds").with(payments(tenant)).header("Idempotency-Key", "k1").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"\",\"amount\":{\"currency\":\"sgd\",\"amountMinor\":-1}}"))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(put("/core/v1/simulator/mode").with(payments(tenant)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    // ---- the simulated hub's link (#348) ------------------------------------------------------------------------------

    static final String CONTROL_SPEC = "api/simulator-control.yaml";

    static String booking(String reference, String direction, long minor, String holdId) {
        return """
                {"reference":"%s","direction":"%s","amount":{"currency":"SGD","amountMinor":%d}%s}"""
                .formatted(reference, direction, minor, holdId == null ? "" : ",\"holdId\":\"" + holdId + "\"");
    }

    ResultActions book(String account, String body) throws Exception {
        return mvc.perform(post("/core/v1/simulator/accounts/" + account + "/bookings").with(operator(tenant))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(openApi().isValid(CONTROL_SPEC));
    }

    ResultActions view(String account) throws Exception {
        return mvc.perform(get("/core/v1/simulator/accounts/" + account).with(operator(tenant)))
                .andExpect(status().isOk()).andExpect(openApi().isValid(CONTROL_SPEC));
    }

    @Test
    void aSettledPaymentIsDebitedOnceByHubReferenceAndItsReturnCreditedOnce() throws Exception {
        // Satish pays SGD 120.00; the hub settles HUB-20261209-000001 and later returns it as RTN-HUB-20261209-000001.
        book(SATISH, booking("HUB-20261209-000001", "DEBIT", 12000, null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.replayed").value(false)).andExpect(jsonPath("$.balanceMinor").value(488000));
        book(SATISH, booking("HUB-20261209-000001", "DEBIT", 12000, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true)).andExpect(jsonPath("$.balanceMinor").value(488000));
        book(SATISH, booking("HUB-20261209-000001", "DEBIT", 99900, null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CORE_BOOKING_REFERENCE_CONFLICT"));
        view(SATISH).andExpect(jsonPath("$.balanceMinor").value(488000)).andExpect(jsonPath("$.availableMinor").value(488000));
        mvc.perform(get("/core/v1/accounts/" + SATISH).with(payments(tenant)))
                .andExpect(jsonPath("$.balance.amountMinor").value(488000)); // the product read sees the same books

        book(SATISH, booking("RTN-HUB-20261209-000001", "CREDIT", 12000, null)).andExpect(status().isCreated());
        book(SATISH, booking("RTN-HUB-20261209-000001", "CREDIT", 12000, null)).andExpect(status().isOk());
        view(SATISH).andExpect(jsonPath("$.balanceMinor").value(500000));

        // A reset forgets the bookings with the rest of the tenant's test bank.
        mvc.perform(post("/core/v1/simulator:reset").with(operator(tenant))).andExpect(status().isNoContent());
        book(SATISH, booking("HUB-20261209-000001", "DEBIT", 12000, null)).andExpect(status().isCreated());
    }

    /** #591, AT-01: S$100.00 from Everyday to Savings is one hub reference with a debit leg and a credit leg, each booked once. */
    @Test
    void aBookTransferIsOneReferenceWithADebitLegAndACreditLegEachBookedOnce() throws Exception {
        book(SATISH, booking("HUB-20261223-000001", "DEBIT", 10000, null)).andExpect(status().isCreated());
        book(SATISH_SAVINGS, booking("HUB-20261223-000001", "CREDIT", 10000, null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.replayed").value(false)).andExpect(jsonPath("$.balanceMinor").value(1010000));
        book(SATISH_SAVINGS, booking("HUB-20261223-000001", "CREDIT", 10000, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.replayed").value(true));
        book(SATISH, booking("HUB-20261223-000001", "DEBIT", 10000, null)).andExpect(status().isOk());
        // The same leg again on another account, or with another amount, is a poison booking.
        book(SATISH, booking("HUB-20261223-000001", "CREDIT", 10000, null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CORE_BOOKING_REFERENCE_CONFLICT"));
        book(SATISH_SAVINGS, booking("HUB-20261223-000001", "CREDIT", 9900, null)).andExpect(status().isConflict());

        view(SATISH).andExpect(jsonPath("$.balanceMinor").value(490000));
        view(SATISH_SAVINGS).andExpect(jsonPath("$.balanceMinor").value(1010000)); // 490000 + 1010000 = the 1500000 before
    }

    @Test
    void anInboundCreditIsBookedOnceAndADebitWithAHoldConsumesIt() throws Exception {
        // SGD 50.00 arrives for Rohan (SGD 300.00).
        book(ROHAN, booking("HUB-IN-000001", "CREDIT", 5000, null)).andExpect(status().isCreated());
        book(ROHAN, booking("HUB-IN-000001", "CREDIT", 5000, null)).andExpect(status().isOk());
        view(ROHAN).andExpect(jsonPath("$.balanceMinor").value(35000));

        // Pattern B: a SGD 125.00 channel hold, consumed by the hub's settled debit, so it is not taken twice.
        String id = holdId(place("k1", hold(SATISH, 12500, payment)).andExpect(status().isCreated()));
        view(SATISH).andExpect(jsonPath("$.availableMinor").value(487500));
        book(SATISH, booking("HUB-20261209-000002", "DEBIT", 12500, id)).andExpect(status().isCreated());
        view(SATISH).andExpect(jsonPath("$.balanceMinor").value(487500)).andExpect(jsonPath("$.availableMinor").value(487500));
        holds(payment).andExpect(jsonPath("$.data[0].status").value("CONSUMED"));
    }

    @Test
    void theBookingCallsNeedTheSimulateScopeAndActOnTheCallersTenantOnly() throws Exception {
        mvc.perform(post("/core/v1/simulator/accounts/" + SATISH + "/bookings").with(payments(tenant))
                .contentType(MediaType.APPLICATION_JSON).content(booking("HUB-X", "DEBIT", 100, null))).andExpect(status().isForbidden());
        mvc.perform(get("/core/v1/simulator/accounts/" + SATISH).with(payments(tenant))).andExpect(status().isForbidden());
        book(SATISH, booking("HUB-X", "DEBIT", 100, null)).andExpect(status().isCreated());
        mvc.perform(get("/core/v1/simulator/accounts/" + SATISH).with(operator("bank-other")))
                .andExpect(jsonPath("$.balanceMinor").value(500000));
        mvc.perform(post("/core/v1/simulator/accounts/" + SATISH + "/bookings").with(operator(tenant))
                .contentType(MediaType.APPLICATION_JSON).content(booking("HUB-Y", "SIDEWAYS", 100, null)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        book("999-999999-9", booking("HUB-Z", "CREDIT", 100, null)).andExpect(status().isNotFound());
    }

    /**
     * #622: a biller settled at this bank is paid book to book, so the core must hold the account the biller names. Without it the
     * hub refuses the bill with AC01, because the debit would have no credit. SP Services is a biller of payments (V9__billers.sql).
     */
    @Test
    void everyBillerSettledAtThisBankNamesACollectionAccountTheCoreHolds() throws Exception {
        String billers = mvc.perform(get("/core/v1/billers").with(payments(tenant))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        java.util.List<String> accounts = new java.util.ArrayList<>(
                com.jayway.jsonpath.JsonPath.<java.util.List<String>>read(billers, "$.data[?(@.settlementBankCode == 'HORUSSGSG')].settlementAccountId"));
        org.assertj.core.api.Assertions.assertThat(accounts).containsExactly("100-900001-0", "100-900002-8");
        accounts.add("acc_01JD000000000000000000SP01");

        for (String account : accounts) {
            view(account).andExpect(jsonPath("$.currency").value("SGD")).andExpect(jsonPath("$.status").value("ACTIVE"))
                    .andExpect(jsonPath("$.balanceMinor").value(0));
        }
    }

    /** #622: Satish repays SGD 25.00 on his own card. His debit lands on the card collection account; a return takes it back. */
    @Test
    void aCardRepaymentMovesTheMoneyToTheCardCollectionAccountAndAReturnMovesItBack() throws Exception {
        String collection = "100-900001-0";
        book(SATISH, booking("HUB-20261224-000622", "DEBIT", 2500, null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.balanceMinor").value(497500));
        book(collection, booking("HUB-20261224-000622", "CREDIT", 2500, null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.balanceMinor").value(2500));
        book(collection, booking("HUB-20261224-000622", "CREDIT", 2500, null)).andExpect(jsonPath("$.replayed").value(true))
                .andExpect(jsonPath("$.balanceMinor").value(2500));

        book(collection, booking("RTN-HUB-20261224-000622", "DEBIT", 2500, null)).andExpect(jsonPath("$.balanceMinor").value(0));
        book(SATISH, booking("RTN-HUB-20261224-000622", "CREDIT", 2500, null)).andExpect(jsonPath("$.balanceMinor").value(500000));
    }

    /** #622: a collection account is the bank's own: no customer owns it, and it has no holder name to confirm a payee against. */
    @Test
    void aCollectionAccountBelongsToTheBankAndHasNoHolderName() throws Exception {
        mvc.perform(get("/core/v1/accounts/100-900001-0").with(payments(tenant))).andExpect(status().isOk())
                .andExpect(openApi().isValid(SPEC)).andExpect(jsonPath("$.customerId").value("BANK-GL"))
                .andExpect(jsonPath("$.holderName").doesNotExist());
    }
}
