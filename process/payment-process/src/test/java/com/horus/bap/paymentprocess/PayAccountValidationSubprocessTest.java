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
import java.util.List;
import java.util.Map;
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

/** Contract and integration tests for {@code pay-account-validation-v1} (on-us FULL scope, W16a). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayAccountValidationSubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer LEDGER_SERVER;
    static final HttpServer CUSTOMER_SERVER;
    static final AtomicInteger DOWNSTREAM_CALLS = new AtomicInteger();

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
                String json = ACCOUNTS.get(accountId);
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
                String json;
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
                sendJson(exchange, 200, json);
            });
            CUSTOMER_SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServers() {
        LEDGER_SERVER.stop(0);
        CUSTOMER_SERVER.stop(0);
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

    private SubprocessResult run(String paymentId, String paymentType, boolean stageEnabled, String partyId,
                                 String debtorAccountId, String creditorAccountId, String currency,
                                 String methodKind, boolean nameConfirmed) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, "uetr-" + paymentId, paymentType, "PWA", 1, 1, stageEnabled);
        try {
            return kit.run("pay-account-validation-v1", paymentId, env, Map.of(
                    "partyId", partyId,
                    "debtorAccountId", debtorAccountId,
                    "creditorAccountId", creditorAccountId,
                    "currency", currency,
                    "methodKind", methodKind,
                    "nameConfirmed", nameConfirmed,
                    "scope", "FULL"));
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
