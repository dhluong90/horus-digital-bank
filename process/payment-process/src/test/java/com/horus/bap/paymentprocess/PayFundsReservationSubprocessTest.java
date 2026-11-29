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
import java.util.concurrent.CopyOnWriteArrayList;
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

/** Contract and integration tests for {@code pay-funds-reservation-v1} (W34). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayFundsReservationSubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer LEDGER_SERVER;
    static final List<String> IDEMPOTENCY_KEYS = new CopyOnWriteArrayList<>();

    static {
        POSTGRES.start();
        try {
            LEDGER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            LEDGER_SERVER.createContext("/api/v1/holds", exchange -> {
                String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                IDEMPOTENCY_KEYS.add(key);
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (body.contains("acc_INSUFF")) {
                    sendJson(exchange, 422, "{\"code\":\"INSUFFICIENT_FUNDS\",\"detail\":\"Insufficient available funds\"}");
                } else if (body.contains("acc_LOCKED")) {
                    sendJson(exchange, 422, "{\"code\":\"MONEY_LOCKED\",\"detail\":\"Funds are in Money Lock\"}");
                } else if (body.contains("acc_COB_REJECT")) {
                    sendJson(exchange, 422, "{\"code\":\"CORE_CLOSED\",\"detail\":\"Core banking closed\"}");
                } else if (body.contains("acc_CORE_DOWN")) {
                    sendJson(exchange, 503, "{\"code\":\"CORE_UNAVAILABLE\",\"detail\":\"Core offline\"}");
                } else if (body.contains("acc_STANDIN")) {
                    sendJson(exchange, 201, "{\"holdId\":\"hld_standin_1\",\"status\":\"STAND_IN_HELD\",\"expiresAt\":\"2026-11-29T12:00:00Z\"}");
                } else {
                    sendJson(exchange, 201, "{\"holdId\":\"hld_01\",\"status\":\"PLACED\",\"expiresAt\":\"2026-11-29T12:00:00Z\"}");
                }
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
        IDEMPOTENCY_KEYS.clear();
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
        String xml = new ClassPathResource("processes/pay-funds-reservation-v1.bpmn")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();
    }

    @Test
    void placesHoldAndDerivesDeterministicIdempotencyKeyPerOccurrence() {
        SubprocessResult first = run("pmt_res_1", 1, "acc_01JD00000000000000000000A1", 20000L);
        assertThat(first.outcome()).isEqualTo("HELD");
        assertThat(first.reasonCode()).isNullOrEmpty();
        assertThat(first.facts())
                .containsEntry("holdId", "hld_01")
                .containsEntry("holdExpiresAt", "2026-11-29T12:00:00Z")
                .containsEntry("standIn", false);

        SubprocessResult secondAttempt = run("pmt_res_1", 2, "acc_01JD00000000000000000000A1", 20000L);
        assertThat(secondAttempt.outcome()).isEqualTo("HELD");

        assertThat(IDEMPOTENCY_KEYS).containsExactly(
                "pmt_res_1:pay-funds-reservation-v1:hold:1",
                "pmt_res_1:pay-funds-reservation-v1:hold:2");
    }

    @Test
    void standInHoldReturnsStandInHeldOutcome() {
        SubprocessResult standIn = run("pmt_res_2", 1, "acc_STANDIN", 10000L);
        assertThat(standIn.outcome()).isEqualTo("STAND_IN_HELD");
        assertThat(standIn.facts())
                .containsEntry("holdId", "hld_standin_1")
                .containsEntry("standIn", true);
    }

    @Test
    void insufficientFundsMoneyLockCobRejectAndCoreUnavailableReturnRefused() {
        assertThat(run("pmt_res_3", 1, "acc_INSUFF", 999999L))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REFUSED", "INSUFFICIENT_FUNDS");

        assertThat(run("pmt_res_4", 1, "acc_LOCKED", 5000L))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REFUSED", "MONEY_LOCKED");

        assertThat(run("pmt_res_5", 1, "acc_COB_REJECT", 5000L))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REFUSED", "CORE_CLOSED");

        assertThat(run("pmt_res_6", 1, "acc_CORE_DOWN", 5000L))
                .extracting(SubprocessResult::outcome, SubprocessResult::reasonCode)
                .containsExactly("REFUSED", "CORE_UNAVAILABLE");
    }

    private SubprocessResult run(String paymentId, int occurrence, String debtorAccountId, long amountMinor) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, "uetr-" + paymentId, "INTERNAL_TRANSFER", "PWA", 1, occurrence, true);
        try {
            return kit.run("pay-funds-reservation-v1", paymentId + "-" + occurrence, env, Map.of(
                    "debtorAccountId", debtorAccountId,
                    "currency", "SGD",
                    "amountMinor", amountMinor));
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
