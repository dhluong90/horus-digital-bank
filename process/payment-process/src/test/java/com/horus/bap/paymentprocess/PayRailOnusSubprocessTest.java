package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter;
import com.horus.bap.paymentprocess.domain.model.SubprocessEnvelope;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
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

/** Contract and integration tests for {@code pay-rail-onus-v1} (W39). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayRailOnusSubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer LEDGER_SERVER;

    private static final Map<String, String> ACCOUNTS = Map.of(
            "acc_01JD00000000000000000000R1",
            "{\"accountId\":\"acc_01JD00000000000000000000R1\",\"partyId\":\"C-1002\",\"currency\":\"SGD\",\"status\":\"ACTIVE\",\"productCode\":\"EVERYDAY\",\"restrictions\":[]}",
            "acc_CLOSED",
            "{\"accountId\":\"acc_CLOSED\",\"partyId\":\"C-1002\",\"currency\":\"SGD\",\"status\":\"CLOSED\",\"productCode\":\"EVERYDAY\",\"restrictions\":[]}",
            "acc_FROZEN",
            "{\"accountId\":\"acc_FROZEN\",\"partyId\":\"C-1004\",\"currency\":\"SGD\",\"status\":\"FROZEN\",\"productCode\":\"EVERYDAY\",\"restrictions\":[\"LEGAL_HOLD\"]}",
            "acc_USD",
            "{\"accountId\":\"acc_USD\",\"partyId\":\"C-1002\",\"currency\":\"USD\",\"status\":\"ACTIVE\",\"productCode\":\"SAVINGS\",\"restrictions\":[]}");

    static {
        POSTGRES.start();
        try {
            LEDGER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            LEDGER_SERVER.createContext("/api/v1/accounts/", exchange -> {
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
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        LEDGER_SERVER.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("payment-process.downstream.ledger-url",
                () -> "http://localhost:" + LEDGER_SERVER.getAddress().getPort());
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
        String xml = new ClassPathResource("processes/pay-rail-onus-v1.bpmn")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();
    }

    @Test
    void validCreditorPassesWithDeterministicRailReferencePerAttempt() {
        SubprocessResult first = run("pmt_onus_1", "7c9e6679-0001", 1, "acc_01JD00000000000000000000R1", "SGD");
        assertThat(first.outcome()).isEqualTo("ACCEPTED");
        assertThat(first.facts())
                .containsEntry("rail", "ONUS")
                .containsEntry("railReference", "7c9e6679-0001-1")
                .containsEntry("schemeStatus", "ACCP");

        SubprocessResult retry = run("pmt_onus_1", "7c9e6679-0001", 2, "acc_01JD00000000000000000000R1", "SGD");
        assertThat(retry.facts()).containsEntry("railReference", "7c9e6679-0001-2");
    }

    @Test
    void closedFrozenMissingOrCurrencyMismatchedCreditorIsRejected() {
        assertThat(run("pmt_onus_2", "7c9e6679-0002", 1, "acc_CLOSED", "SGD"))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "CREDITOR_CANNOT_RECEIVE");

        assertThat(run("pmt_onus_3", "7c9e6679-0003", 1, "acc_FROZEN", "SGD"))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "CREDITOR_CANNOT_RECEIVE");

        assertThat(run("pmt_onus_4", "7c9e6679-0004", 1, "acc_MISSING", "SGD"))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "CREDITOR_ACCOUNT_INVALID");

        assertThat(run("pmt_onus_5", "7c9e6679-0005", 1, "acc_USD", "SGD"))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REJECTED", "CURRENCY_MISMATCH");
    }

    private SubprocessResult run(String paymentId, String uetr, int occurrence, String creditorAccountId, String currency) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, uetr, "INTERNAL_TRANSFER", "PWA", 1, occurrence, true);
        try {
            return kit.run("pay-rail-onus-v1", paymentId + "-" + occurrence, env, Map.of(
                    "creditorAccountId", creditorAccountId,
                    "currency", currency));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(body);
        }
    }
}
