package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
import com.horus.bap.paymentprocess.domain.model.SubprocessEnvelope;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Contract and integration tests for {@code pay-account-validation-v1} (W16a, W16b, W16c). */
@SpringBootTest(properties = {
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayAccountValidationSubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer LEDGER_SERVER;
    static final HttpServer CUSTOMER_SERVER;
    static final HttpServer PAYMENTS_SERVER;
    static final AtomicInteger DOWNSTREAM_CALLS = new AtomicInteger();
    static final AtomicInteger PROXY_CONFIRM_CALLS = new AtomicInteger();
    static final Map<String, String> DYNAMIC_ACCOUNTS = new ConcurrentHashMap<>();
    static final Map<String, String> DYNAMIC_RELATIONSHIPS = new ConcurrentHashMap<>();

    private static final String A1 = "acc_01JD00000000000000000000A1";
    private static final String A2 = "acc_01JD00000000000000000000A2";
    private static final String R1 = "acc_01JD00000000000000000000R1";
    private static final String X1 = "acc_01JD00000000000000000000X1";
    private static final String CLOSED = "acc_CLOSED";
    private static final String DORMANT = "acc_DORMANT";
    private static final String USD = "acc_USD";
    private static final String FD = "acc_FD";
    private static final String JOINT_ALL = "acc_JOINT_ALL";
    private static final String UNOWNED = "acc_UNOWNED";

    private static final Map<String, String> ACCOUNTS = Map.of(
            A1, accountJson(A1, "C-1001", "SGD", "ACTIVE", "EVERYDAY", "[]"),
            A2, accountJson(A2, "C-1001", "SGD", "ACTIVE", "SAVINGS", "[]"),
            R1, accountJson(R1, "C-1002", "SGD", "ACTIVE", "EVERYDAY", "[]"),
            X1, accountJson(X1, "C-1004", "SGD", "FROZEN", "EVERYDAY", "[\"LEGAL_HOLD\"]"),
            CLOSED, accountJson(CLOSED, "C-1001", "SGD", "CLOSED", "EVERYDAY", "[]"),
            DORMANT, accountJson(DORMANT, "C-1001", "SGD", "DORMANT", "SAVINGS", "[]"),
            USD, accountJson(USD, "C-1001", "USD", "ACTIVE", "SAVINGS", "[]"),
            FD, accountJson(FD, "C-1001", "SGD", "ACTIVE", "FIXED_DEPOSIT", "[]"),
            JOINT_ALL, accountJson(JOINT_ALL, "C-1001", "SGD", "ACTIVE", "SAVINGS", "[]"),
            UNOWNED, accountJson(UNOWNED, "C-1002", "SGD", "ACTIVE", "EVERYDAY", "[]"));

    static {
        POSTGRES.start();
        try {
            LEDGER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            LEDGER_SERVER.createContext("/api/v1/accounts/", exchange -> {
                DOWNSTREAM_CALLS.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String accountId = path.substring("/api/v1/accounts/".length(), path.length() - "/facts".length());
                String json = DYNAMIC_ACCOUNTS.getOrDefault(accountId, ACCOUNTS.get(accountId));
                int status = json == null ? 404 : 200;
                if (json == null) {
                    json = "{\"code\":\"ACCOUNT_NOT_FOUND\",\"message\":\"Account not found\"}";
                }
                sendJson(exchange, status, json);
            });
            LEDGER_SERVER.start();

            CUSTOMER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            CUSTOMER_SERVER.createContext("/api/v1/parties/", exchange -> {
                DOWNSTREAM_CALLS.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String accountId = path.substring(path.lastIndexOf('/') + 1);
                String json = DYNAMIC_RELATIONSHIPS.get(accountId);
                if (json == null) {
                    if (UNOWNED.equals(accountId)) {
                        json = "{\"partyId\":\"C-1001\",\"accountId\":\"" + accountId
                                + "\",\"linked\":false,\"relationshipType\":\"NONE\",\"mandateType\":\"NONE\",\"canDebit\":false}";
                    } else if (JOINT_ALL.equals(accountId)) {
                        json = "{\"partyId\":\"C-1001\",\"accountId\":\"" + accountId
                                + "\",\"linked\":true,\"relationshipType\":\"JOINT_HOLDER\",\"mandateType\":\"JOINT_ALL\",\"canDebit\":false}";
                    } else {
                        json = "{\"partyId\":\"C-1001\",\"accountId\":\"" + accountId
                                + "\",\"linked\":true,\"relationshipType\":\"OWNER\",\"mandateType\":\"SINGLE\",\"canDebit\":true}";
                    }
                }
                sendJson(exchange, 200, json);
            });
            CUSTOMER_SERVER.start();

            PAYMENTS_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            PAYMENTS_SERVER.createContext("/api/v1/proxy-lookups/", exchange -> {
                DOWNSTREAM_CALLS.incrementAndGet();
                PROXY_CONFIRM_CALLS.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String lookupId = path.substring("/api/v1/proxy-lookups/".length(), path.length() - ":confirm".length());
                switch (lookupId) {
                    case "pxl_ok_onus" -> sendJson(exchange, 200,
                            "{\"lookupId\":\"pxl_ok_onus\",\"partyId\":\"C-1001\",\"proxyType\":\"MOBILE\","
                                    + "\"proxyValue\":\"+6591112222\",\"bankCode\":\"HORUSSGSG\",\"accountNumber\":\"" + R1 + "\","
                                    + "\"payeeNameMasked\":\"R*** T***\",\"onUs\":true,\"status\":\"CONFIRMED\"}");
                    case "pxl_ok_fast" -> sendJson(exchange, 200,
                            "{\"lookupId\":\"pxl_ok_fast\",\"partyId\":\"C-1001\",\"proxyType\":\"NRIC\","
                                    + "\"proxyValue\":\"S1234567A\",\"bankCode\":\"DBSSSGSG\",\"accountNumber\":\"1234567890\","
                                    + "\"payeeNameMasked\":\"T** S***\",\"onUs\":false,\"status\":\"CONFIRMED\"}");
                    case "pxl_already" -> sendJson(exchange, 409,
                            "{\"code\":\"PROXY_LOOKUP_ALREADY_CONFIRMED\",\"detail\":\"Proxy lookup already confirmed\"}");
                    case "pxl_expired" -> sendJson(exchange, 409,
                            "{\"code\":\"PROXY_LOOKUP_EXPIRED\",\"detail\":\"Proxy lookup expired\"}");
                    default -> sendJson(exchange, 404,
                            "{\"code\":\"PROXY_LOOKUP_NOT_FOUND\",\"detail\":\"Proxy lookup not found\"}");
                }
            });
            PAYMENTS_SERVER.createContext("/api/v1/fast-participants/", exchange -> {
                DOWNSTREAM_CALLS.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String bankCode = path.substring("/api/v1/fast-participants/".length());
                switch (bankCode) {
                    case "DBSSSGSG" -> sendJson(exchange, 200,
                            "{\"bankCode\":\"DBSSSGSG\",\"bankName\":\"DBS Bank Ltd\",\"bic\":\"DBSSSGSG\","
                                    + "\"accountFormatRegex\":\"^[0-9][0-9-]{7,14}[0-9]$\",\"minLength\":9,\"maxLength\":16,\"active\":true}");
                    case "INACTBK" -> sendJson(exchange, 200,
                            "{\"bankCode\":\"INACTBK\",\"bankName\":\"Inactive Bank\",\"bic\":\"INACTBK\","
                                    + "\"accountFormatRegex\":\"^[0-9]{10}$\",\"minLength\":10,\"maxLength\":10,\"active\":false}");
                    default -> sendJson(exchange, 404,
                            "{\"code\":\"FAST_PARTICIPANT_NOT_FOUND\",\"detail\":\"FAST participant not found\"}");
                }
            });
            PAYMENTS_SERVER.createContext("/api/v1/billers/", exchange -> {
                DOWNSTREAM_CALLS.incrementAndGet();
                String path = exchange.getRequestURI().getPath();
                String billerCode = path.substring("/api/v1/billers/".length());
                switch (billerCode) {
                    case "SP-SERVICES" -> sendJson(exchange, 200,
                            "{\"billerCode\":\"SP-SERVICES\",\"billerName\":\"SP Services Ltd\",\"settlementMode\":\"ONUS\","
                                    + "\"settlementAccountId\":\"acc_01JD000000000000000000SP01\",\"settlementBankCode\":\"HORUSSGSG\","
                                    + "\"referenceRegex\":\"^[0-9]{10}$\",\"status\":\"ACTIVE\"}");
                    case "SINGTEL" -> sendJson(exchange, 200,
                            "{\"billerCode\":\"SINGTEL\",\"billerName\":\"Singtel Ltd\",\"settlementMode\":\"FAST\","
                                    + "\"settlementAccountId\":\"1234567890\",\"settlementBankCode\":\"DBSSSGSG\","
                                    + "\"referenceRegex\":\"^[A-Z0-9]{8,12}$\",\"status\":\"ACTIVE\"}");
                    case "INACTIVE-BILLER" -> sendJson(exchange, 200,
                            "{\"billerCode\":\"INACTIVE-BILLER\",\"billerName\":\"Old Co\",\"settlementMode\":\"ONUS\","
                                    + "\"settlementAccountId\":\"acc_OLD\",\"settlementBankCode\":\"HORUSSGSG\","
                                    + "\"referenceRegex\":\"^[0-9]{10}$\",\"status\":\"INACTIVE\"}");
                    default -> sendJson(exchange, 404,
                            "{\"code\":\"BILLER_NOT_FOUND\",\"detail\":\"Biller not found\"}");
                }
            });
            PAYMENTS_SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServers() {
        LEDGER_SERVER.stop(0);
        CUSTOMER_SERVER.stop(0);
        PAYMENTS_SERVER.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("payment-process.downstream.ledger-url",
                () -> "http://localhost:" + LEDGER_SERVER.getAddress().getPort());
        r.add("payment-process.downstream.customer-url",
                () -> "http://localhost:" + CUSTOMER_SERVER.getAddress().getPort());
        r.add("payment-process.downstream.payments-url",
                () -> "http://localhost:" + PAYMENTS_SERVER.getAddress().getPort());
    }

    @TestConfiguration
    static class TestBeans {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("unused");
            };
        }
    }

    @Autowired ProcessEngine engine;

    @BeforeEach
    void signIn() {
        DOWNSTREAM_CALLS.set(0);
        PROXY_CONFIRM_CALLS.set(0);
        DYNAMIC_ACCOUNTS.clear();
        DYNAMIC_RELATIONSHIPS.clear();
        Jwt jwt = Jwt.withTokenValue("t").header("alg", "none").claim("tenant_id", "bank-a").claim("sub", "tester").build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_TEST"))));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void bpmnPassesSubprocessLinter() throws Exception {
        String xml = new ClassPathResource("processes/pay-account-validation-v1.bpmn")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();
    }

    @Test
    void validOnUsThirdPartyTransferPassesWithResolvedCreditorAndDecisions() {
        SubprocessResult result = run("pmt_val_1", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD", "ON_US_ACCOUNT", true);

        assertThat(result.outcome()).isEqualTo("VALID");
        assertThat(result.reasonCode()).isNullOrEmpty();
        assertThat(result.decisions()).containsExactly(
                new StageDecision("pay-account-validation", 1, "AV-DEFAULT-VALID"),
                new StageDecision("pay-payee-confirmation", 1, "PC-CONFIRMED-DEFAULT"));
        assertThat(result.facts()).containsEntry("debitAccountCurrency", "SGD");
        assertThat(result.facts().get("creditorResolved")).isInstanceOfSatisfying(Map.class, resolved -> {
            assertThat(resolved).containsEntry("accountId", R1).containsEntry("bankCode", "HORUSSGSG").containsEntry("onUs", true);
        });
    }

    @Test
    void ownAccountTransferPassesWithoutNameConfirmation() {
        SubprocessResult result = run("pmt_val_2", "OWN_TRANSFER", true, "C-1001", A1, A2, "SGD", "OWN_ACCOUNT", false);

        assertThat(result.outcome()).isEqualTo("VALID");
        assertThat(result.decisions()).containsExactly(
                new StageDecision("pay-account-validation", 1, "AV-DEFAULT-VALID"),
                new StageDecision("pay-payee-confirmation", 1, "PC-OWN-ACCOUNT"));
        assertThat(result.facts()).containsEntry("payeeNameMasked", "");
    }

    @Test
    void unconfirmedThirdPartyPayeeIsRejected() {
        SubprocessResult result = run("pmt_val_3", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD", "ON_US_ACCOUNT", false);

        assertThat(result.outcome()).isEqualTo("REJECTED");
        assertThat(result.reasonCode()).isEqualTo("PAYEE_NOT_CONFIRMED");
    }

    @Test
    void hardCheckAndStatusRefusalsReturnSpecificReasons() {
        assertThat(run("pmt_val_4", "INTERNAL_TRANSFER", true, "C-1001", "acc_MISSING", R1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "ACCOUNT_NOT_FOUND");

        assertThat(run("pmt_val_5", "INTERNAL_TRANSFER", true, "C-1001", UNOWNED, R1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "ACCOUNT_NOT_OWNED");

        assertThat(run("pmt_val_6", "INTERNAL_TRANSFER", true, "C-1001", CLOSED, R1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "ACCOUNT_NOT_ACTIVE");

        assertThat(run("pmt_val_7", "INTERNAL_TRANSFER", true, "C-1004", X1, R1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "ACCOUNT_RESTRICTED");

        assertThat(run("pmt_val_8", "INTERNAL_TRANSFER", true, "C-1001", DORMANT, R1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "ACCOUNT_DORMANT");

        assertThat(run("pmt_val_9", "INTERNAL_TRANSFER", true, "C-1001", A1, A1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "SAME_ACCOUNT");

        assertThat(run("pmt_val_10", "SG_P2P", true, "C-1001", USD, R1, "SGD", "ON_US_ACCOUNT", true))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "CURRENCY_MISMATCH");
    }

    @Test
    void productMandateAndCreditorAccountRulesAreEnforced() {
        SubprocessResult fd = run("pmt_val_11", "INTERNAL_TRANSFER", true, "C-1001", FD, R1, "SGD", "ON_US_ACCOUNT", true);
        assertThat(fd.outcome()).isEqualTo("REJECTED");
        assertThat(fd.reasonCode()).isEqualTo("ACCOUNT_NOT_ELIGIBLE");
        assertThat(fd.decisions()).containsExactly(new StageDecision("pay-account-validation", 1, "AV-PRODUCT-INELIGIBLE"));

        SubprocessResult joint = run("pmt_val_12", "INTERNAL_TRANSFER", true, "C-1001", JOINT_ALL, R1, "SGD", "ON_US_ACCOUNT", true);
        assertThat(joint.outcome()).isEqualTo("REJECTED");
        assertThat(joint.reasonCode()).isEqualTo("MANDATE_INSUFFICIENT");

        SubprocessResult badCred = run("pmt_val_13", "INTERNAL_TRANSFER", true, "C-1001", A1, "acc_NOPE", "SGD", "ON_US_ACCOUNT", true);
        assertThat(badCred.outcome()).isEqualTo("REJECTED");
        assertThat(badCred.reasonCode()).isEqualTo("CREDITOR_ACCOUNT_INVALID");

        SubprocessResult frozenCred = run("pmt_val_14", "INTERNAL_TRANSFER", true, "C-1001", A1, X1, "SGD", "ON_US_ACCOUNT", true);
        assertThat(frozenCred.outcome()).isEqualTo("REJECTED");
        assertThat(frozenCred.reasonCode()).isEqualTo("CREDITOR_CANNOT_RECEIVE");
    }

    @Test
    void disabledStageSkipsWithZeroHttpCalls() {
        SubprocessResult skipped = run("pmt_val_15", "INTERNAL_TRANSFER", false, "C-1001", A1, R1, "SGD", "ON_US_ACCOUNT", true);
        assertThat(skipped).isEqualTo(SubprocessResult.skipped());
        assertThat(DOWNSTREAM_CALLS.get()).isZero();
    }

    @Test
    void proxyLookupConfirmPassesAndRefusesNotFoundAlreadyConfirmedAndExpired() {
        SubprocessResult onUsProxy = runWithExtras("pmt_val_px1", "SG_P2P", true, "C-1001", A1, "", "SGD",
                "PAYNOW_MOBILE", true, "FULL", 1, Map.of("lookupId", "pxl_ok_onus"));
        assertThat(onUsProxy.outcome()).isEqualTo("VALID");
        assertThat(onUsProxy.facts()).containsEntry("payeeNameMasked", "R*** T***");
        assertThat(onUsProxy.facts().get("creditorResolved")).isInstanceOfSatisfying(Map.class, resolved ->
                assertThat(resolved).containsEntry("accountId", R1).containsEntry("bankCode", "HORUSSGSG").containsEntry("onUs", true));

        SubprocessResult fastProxy = runWithExtras("pmt_val_px2", "SG_P2P", true, "C-1001", A1, "", "SGD",
                "PAYNOW_NRIC", true, "FULL", 1, Map.of("lookupId", "pxl_ok_fast"));
        assertThat(fastProxy.outcome()).isEqualTo("VALID");
        assertThat(fastProxy.facts()).containsEntry("payeeNameMasked", "T** S***");
        assertThat(fastProxy.facts().get("creditorResolved")).isInstanceOfSatisfying(Map.class, resolved ->
                assertThat(resolved).containsEntry("accountId", "1234567890").containsEntry("bankCode", "DBSSSGSG").containsEntry("onUs", false));

        assertThat(runWithExtras("pmt_val_px3", "SG_P2P", true, "C-1001", A1, "", "SGD",
                "PAYNOW_MOBILE", true, "FULL", 1, Map.of("lookupId", "pxl_missing")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "PROXY_LOOKUP_NOT_FOUND");

        assertThat(runWithExtras("pmt_val_px4", "SG_P2P", true, "C-1001", A1, "", "SGD",
                "PAYNOW_MOBILE", true, "FULL", 1, Map.of("lookupId", "pxl_already")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "PROXY_LOOKUP_ALREADY_CONFIRMED");

        assertThat(runWithExtras("pmt_val_px5", "SG_P2P", true, "C-1001", A1, "", "SGD",
                "PAYNOW_UEN", true, "FULL", 1, Map.of("lookupId", "pxl_expired")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "PROXY_LOOKUP_EXPIRED");
    }

    @Test
    void fastParticipantBankCodeAndAccountFormatPassAndRefuse() {
        SubprocessResult passed = runWithExtras("pmt_val_fast1", "SG_FAST", true, "C-1001", A1, "1234567890", "SGD",
                "FAST_ACCOUNT", true, "FULL", 1, Map.of("bankCode", "DBSSSGSG"));
        assertThat(passed.outcome()).isEqualTo("VALID");
        assertThat(passed.decisions()).containsExactly(
                new StageDecision("pay-account-validation", 1, "AV-DEFAULT-VALID"),
                new StageDecision("pay-payee-confirmation", 1, "PC-FAST-WARNING"));
        assertThat(passed.facts().get("creditorResolved")).isInstanceOfSatisfying(Map.class, resolved ->
                assertThat(resolved).containsEntry("accountId", "1234567890").containsEntry("bankCode", "DBSSSGSG").containsEntry("onUs", false));

        // #291: the name Satish typed for the other bank's account is only ever shown masked.
        SubprocessResult named = runWithExtras("pmt_val_fast5", "SG_FAST_ACCOUNT", true, "C-1001", A1, "1234567890", "SGD",
                "FAST_ACCOUNT", true, "FULL", 1, Map.of("bankCode", "DBSSSGSG", "creditorName", "Lim Mei Ling"));
        assertThat(named.outcome()).isEqualTo("VALID");
        assertThat(named.facts()).containsEntry("payeeNameMasked", "L*** M*** L***");

        assertThat(runWithExtras("pmt_val_fast2", "SG_FAST", true, "C-1001", A1, "1234567890", "SGD",
                "FAST_ACCOUNT", true, "FULL", 1, Map.of("bankCode", "UNKNOWNBK")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "BANK_CODE_INVALID");

        assertThat(runWithExtras("pmt_val_fast3", "SG_FAST", true, "C-1001", A1, "1234567890", "SGD",
                "FAST_ACCOUNT", true, "FULL", 1, Map.of("bankCode", "INACTBK")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "BANK_CODE_INVALID");

        assertThat(runWithExtras("pmt_val_fast4", "SG_FAST", true, "C-1001", A1, "BAD-ACCT", "SGD",
                "FAST_ACCOUNT", true, "FULL", 1, Map.of("bankCode", "DBSSSGSG")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "ACCOUNT_FORMAT_INVALID");
    }

    @Test
    void billerOnUsAndFastPassAndRefuseUnknownOrInvalidReference() {
        SubprocessResult onUsBiller = runWithExtras("pmt_val_bill1", "BILL_PAYMENT", true, "C-1001", A1, "", "SGD",
                "BILLER", true, "FULL", 1, Map.of("billerCode", "SP-SERVICES", "billRef", "1234567890"));
        assertThat(onUsBiller.outcome()).isEqualTo("VALID");
        assertThat(onUsBiller.facts().get("creditorResolved")).isInstanceOfSatisfying(Map.class, resolved ->
                assertThat(resolved)
                        .containsEntry("billerCode", "SP-SERVICES")
                        .containsEntry("settlementMode", "ONUS")
                        .containsEntry("accountId", "acc_01JD000000000000000000SP01")
                        .containsEntry("bankCode", "HORUSSGSG")
                        .containsEntry("onUs", true));

        SubprocessResult fastBiller = runWithExtras("pmt_val_bill2", "BILL_PAYMENT", true, "C-1001", A1, "", "SGD",
                "BILLER", true, "FULL", 1, Map.of("billerCode", "SINGTEL", "billRef", "ST12345678"));
        assertThat(fastBiller.outcome()).isEqualTo("VALID");
        assertThat(fastBiller.facts().get("creditorResolved")).isInstanceOfSatisfying(Map.class, resolved ->
                assertThat(resolved)
                        .containsEntry("billerCode", "SINGTEL")
                        .containsEntry("settlementMode", "FAST")
                        .containsEntry("accountId", "1234567890")
                        .containsEntry("bankCode", "DBSSSGSG")
                        .containsEntry("onUs", false));

        assertThat(runWithExtras("pmt_val_bill3", "BILL_PAYMENT", true, "C-1001", A1, "", "SGD",
                "BILLER", true, "FULL", 1, Map.of("billerCode", "NO-SUCH-BILLER", "billRef", "1234567890")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "BILLER_NOT_FOUND");

        assertThat(runWithExtras("pmt_val_bill4", "BILL_PAYMENT", true, "C-1001", A1, "", "SGD",
                "BILLER", true, "FULL", 1, Map.of("billerCode", "INACTIVE-BILLER", "billRef", "1234567890")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "BILLER_NOT_FOUND");

        assertThat(runWithExtras("pmt_val_bill5", "BILL_PAYMENT", true, "C-1001", A1, "", "SGD",
                "BILLER", true, "FULL", 1, Map.of("billerCode", "SP-SERVICES", "billRef", "INVALID")))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "BILL_REF_INVALID");
    }

    @Test
    void recheckPassesWhenUnchangedRefusesWhenRestrictedAndSkipsSecondProxyConfirm() {
        SubprocessResult unchanged = runWithExtras("pmt_val_rc1", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD",
                "ON_US_ACCOUNT", true, "RECHECK", 2, Map.of());
        assertThat(unchanged.outcome()).isEqualTo("VALID");

        // Debtor restricted between FULL and RECHECK passes
        DYNAMIC_ACCOUNTS.put(A1, accountJson(A1, "C-1001", "SGD", "FROZEN", "EVERYDAY", "[\"FRAUD_HOLD\"]"));
        SubprocessResult debtorRestricted = runWithExtras("pmt_val_rc2", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD",
                "ON_US_ACCOUNT", true, "RECHECK", 2, Map.of());
        assertThat(debtorRestricted.outcome()).isEqualTo("REJECTED");
        assertThat(debtorRestricted.reasonCode()).isEqualTo("ACCOUNT_RESTRICTED");

        // Debtor closed between FULL and RECHECK passes
        DYNAMIC_ACCOUNTS.put(A1, accountJson(A1, "C-1001", "SGD", "CLOSED", "EVERYDAY", "[]"));
        SubprocessResult debtorClosed = runWithExtras("pmt_val_rc3", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD",
                "ON_US_ACCOUNT", true, "RECHECK", 2, Map.of());
        assertThat(debtorClosed.outcome()).isEqualTo("REJECTED");
        assertThat(debtorClosed.reasonCode()).isEqualTo("ACCOUNT_NOT_ACTIVE");

        // Reset debtor to ACTIVE, freeze creditor in between
        DYNAMIC_ACCOUNTS.clear();
        DYNAMIC_ACCOUNTS.put(R1, accountJson(R1, "C-1002", "SGD", "FROZEN", "EVERYDAY", "[\"LEGAL_HOLD\"]"));
        SubprocessResult creditorRestricted = runWithExtras("pmt_val_rc4", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD",
                "ON_US_ACCOUNT", true, "RECHECK", 2, Map.of());
        assertThat(creditorRestricted.outcome()).isEqualTo("REJECTED");
        assertThat(creditorRestricted.reasonCode()).isEqualTo("CREDITOR_CANNOT_RECEIVE");

        // Mandate downgraded in between
        DYNAMIC_ACCOUNTS.clear();
        DYNAMIC_RELATIONSHIPS.put(A1, "{\"partyId\":\"C-1001\",\"accountId\":\"" + A1
                + "\",\"linked\":true,\"relationshipType\":\"JOINT_HOLDER\",\"mandateType\":\"VIEW_ONLY\",\"canDebit\":false}");
        SubprocessResult mandateRevoked = runWithExtras("pmt_val_rc5", "INTERNAL_TRANSFER", true, "C-1001", A1, R1, "SGD",
                "ON_US_ACCOUNT", true, "RECHECK", 2, Map.of());
        assertThat(mandateRevoked.outcome()).isEqualTo("REJECTED");
        assertThat(mandateRevoked.reasonCode()).isEqualTo("MANDATE_INSUFFICIENT");

        // Proxy RECHECK skips first-pass-only confirmProxyLookup (pxl_already would 409 if called again)
        DYNAMIC_RELATIONSHIPS.clear();
        SubprocessResult proxyRecheck = runWithExtras("pmt_val_rc6", "SG_P2P", true, "C-1001", A1, "", "SGD",
                "PAYNOW_MOBILE", true, "RECHECK", 2, Map.of("lookupId", "pxl_already"));
        assertThat(proxyRecheck.outcome()).isEqualTo("VALID");
        assertThat(PROXY_CONFIRM_CALLS.get()).isZero();
    }

    private SubprocessResult run(String paymentId, String paymentType, boolean stageEnabled, String partyId,
                                 String debtorAccountId, String creditorAccountId, String currency,
                                 String methodKind, boolean nameConfirmed) {
        return runWithExtras(paymentId, paymentType, stageEnabled, partyId, debtorAccountId, creditorAccountId,
                currency, methodKind, nameConfirmed, "FULL", 1, Map.of());
    }

    private SubprocessResult runWithExtras(String paymentId, String paymentType, boolean stageEnabled, String partyId,
                                           String debtorAccountId, String creditorAccountId, String currency,
                                           String methodKind, boolean nameConfirmed, String scope, int occurrence,
                                           Map<String, Object> extras) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, "uetr-" + paymentId, paymentType, "PWA", 1, occurrence, stageEnabled);
        Map<String, Object> inputs = new LinkedHashMap<>();
        inputs.put("partyId", partyId);
        inputs.put("debtorAccountId", debtorAccountId);
        inputs.put("creditorAccountId", creditorAccountId);
        inputs.put("currency", currency);
        inputs.put("methodKind", methodKind);
        inputs.put("nameConfirmed", nameConfirmed);
        inputs.put("scope", scope);
        inputs.put("creditorName", ""); // the payment-order parent always passes it; blank for an account at this bank
        inputs.putAll(extras);
        try {
            return kit.run("pay-account-validation-v1", paymentId, env, inputs);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static String accountJson(String accountId, String partyId, String currency, String status,
                                      String productCode, String restrictionsJson) {
        return "{\"accountId\":\"" + accountId + "\",\"partyId\":\"" + partyId + "\",\"currency\":\"" + currency
                + "\",\"status\":\"" + status + "\",\"productCode\":\"" + productCode
                + "\",\"restrictions\":" + restrictionsJson + "}";
    }

    private static void sendJson(com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }
}
