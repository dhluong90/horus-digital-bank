package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.paymentprocess.application.service.BpmnSubprocessLinter;
import com.horus.bap.paymentprocess.domain.model.StageDecision;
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

/** Contract and integration tests for {@code pay-notify-v1} (W54). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
       
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayNotifySubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer CUSTOMER_SERVER;
    static final List<String> CAPTURED_BODIES = new CopyOnWriteArrayList<>();
    static final List<String> CAPTURED_KEYS = new CopyOnWriteArrayList<>();
    static final AtomicInteger ALERT_SEQ = new AtomicInteger();

    static {
        POSTGRES.start();
        try {
            CUSTOMER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            CUSTOMER_SERVER.createContext("/api/v1/alerts", exchange -> {
                CAPTURED_KEYS.add(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
                CAPTURED_BODIES.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                int id = ALERT_SEQ.incrementAndGet();
                sendJson(exchange, 201, "{\"alertId\":\"alt_" + id + "\",\"status\":\"SENT\"}");
            });
            CUSTOMER_SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        CUSTOMER_SERVER.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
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
        CAPTURED_BODIES.clear();
        CAPTURED_KEYS.clear();
        ALERT_SEQ.set(0);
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
        String xml = new ClassPathResource("processes/pay-notify-v1.bpmn")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();
    }

    @Test
    void completedAndRejectedPaymentsProduceExpectedAlertMessages() {
        SubprocessResult completed = run("pmt_ntf_1", "INTERNAL_TRANSFER", true, "COMPLETED", true);
        assertThat(completed.outcome()).isEqualTo("SENT");
        assertThat(completed.decisions()).containsExactly(new StageDecision("pay-notification", 1, "NTF-COMPLETED"));
        assertThat(completed.facts())
                .containsEntry("alertId", "alt_1")
                .containsEntry("channel", "PUSH_AND_EMAIL")
                .containsEntry("template", "PAYMENT_COMPLETED");

        SubprocessResult rejected = run("pmt_ntf_2", "INTERNAL_TRANSFER", true, "REJECTED", true);
        assertThat(rejected.outcome()).isEqualTo("SENT");
        assertThat(rejected.decisions())
                .containsExactly(new StageDecision("pay-notification", 1, "NTF-FAILURE-DEFAULT"));
        assertThat(rejected.facts())
                .containsEntry("alertId", "alt_2")
                .containsEntry("channel", "PUSH")
                .containsEntry("template", "PAYMENT_NOT_COMPLETED");

        assertThat(CAPTURED_KEYS).containsExactly(
                "pmt_ntf_1:pay-notify-v1:alert:1",
                "pmt_ntf_2:pay-notify-v1:alert:1");
        assertThat(CAPTURED_BODIES.get(0)).contains("PAYMENT_COMPLETED").contains("Your payment has been sent");
        assertThat(CAPTURED_BODIES.get(1)).contains("PAYMENT_NOT_COMPLETED").contains("no funds were deducted");
        // the process knows the amount and the payee; the message does not (D-162)
        assertThat(CAPTURED_BODIES).allSatisfy(b -> assertThat(b).doesNotContain("20000").doesNotContain("SGD").doesNotContain("R***"));
    }

    @Test
    void ownTransferBelowThresholdOrDisabledStageSkipsWithZeroHttpCalls() {
        SubprocessResult own = run("pmt_ntf_3", "OWN_TRANSFER", true, "COMPLETED", true);
        assertThat(own.outcome()).isEqualTo("SKIPPED");
        assertThat(own.decisions())
                .containsExactly(new StageDecision("pay-notification", 1, "NTF-OWN-TRANSFER-SKIP"));

        SubprocessResult belowThreshold = run("pmt_ntf_4", "SG_P2P", true, "COMPLETED", false);
        assertThat(belowThreshold.outcome()).isEqualTo("SKIPPED");
        assertThat(belowThreshold.decisions())
                .containsExactly(new StageDecision("pay-notification", 1, "NTF-BELOW-THRESHOLD-SKIP"));

        SubprocessResult disabled = run("pmt_ntf_5", "INTERNAL_TRANSFER", false, "COMPLETED", true);
        assertThat(disabled).isEqualTo(SubprocessResult.skipped());

        assertThat(CAPTURED_KEYS).isEmpty();
    }

    private SubprocessResult run(String paymentId, String paymentType, boolean stageEnabled,
                                 String event, boolean aboveThreshold) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, "uetr-" + paymentId, paymentType, "PWA", 1, 1, stageEnabled);
        try {
            return kit.run("pay-notify-v1", paymentId, env, Map.of(
                    "partyId", "C-1001",
                    "event", event,
                    "aboveThreshold", aboveThreshold,
                    "currency", "SGD",
                    "amountMinor", 20000L,
                    "payeeNameMasked", "R*** N***"));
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
