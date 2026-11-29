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

/** Contract and integration tests for {@code pay-posting-v1} (W48a). */
@SpringBootTest(properties = {
        "payment-process.downstream.payments-url=http://unused",
        "horus.bpm.processes.jobs.poll-interval=50ms",
        "horus.bpm.processes.security.role-permissions.ROLE_TEST=processes:start,processes:read"
})
@ActiveProfiles("dev")
class PayPostingSubprocessTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final HttpServer LEDGER_SERVER;
    static final List<String> CAPTURED_SCHEMES = new CopyOnWriteArrayList<>();
    static final List<String> CAPTURED_KEYS = new CopyOnWriteArrayList<>();
    static final AtomicInteger POST_COUNTER = new AtomicInteger();

    static {
        POSTGRES.start();
        try {
            LEDGER_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            LEDGER_SERVER.createContext("/api/v1/holds/", exchange -> {
                String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                CAPTURED_KEYS.add(key);
                String scheme = body.contains("ONUS_BILL") ? "ONUS_BILL" : "ONUS_TRANSFER";
                CAPTURED_SCHEMES.add(scheme);
                String path = exchange.getRequestURI().getPath();
                String status = "POSTED";
                String sync = "SYNCED";
                if (path.contains("hld_sync_pending")) {
                    sync = "PENDING";
                } else if (path.contains("hld_standin")) {
                    status = "STAND_IN_PENDING";
                    sync = "STAND_IN_PENDING";
                } else if (path.contains("hld_suspense")) {
                    status = "SUSPENSE";
                }
                int seq = POST_COUNTER.incrementAndGet();
                String json = "{\"journalId\":\"jnl_" + seq + "\",\"postingScheme\":\"" + scheme
                        + "\",\"status\":\"" + status + "\",\"coreSyncStatus\":\"" + sync
                        + "\",\"coreReference\":\"core_jnl_" + seq + "\"}";
                sendJson(exchange, 200, json);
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
        CAPTURED_SCHEMES.clear();
        CAPTURED_KEYS.clear();
        POST_COUNTER.set(0);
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
        String xml = new ClassPathResource("processes/pay-posting-v1.bpmn")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(new BpmnSubprocessLinter().lintSubprocess(xml)).isEmpty();
    }

    @Test
    void postsOnusTransferAndOnusBillWithExpectedSchemesAndIds() {
        SubprocessResult transfer = run("pmt_post_1", 1, "INTERNAL_TRANSFER", "hld_trf_1", "ONUS_TRANSFER",
                "acc_01JD00000000000000000000R1");
        assertThat(transfer.outcome()).isEqualTo("POSTED");
        assertThat(transfer.facts())
                .containsEntry("journalId", "jnl_1")
                .containsEntry("coreJournalId", "core_jnl_1")
                .containsEntry("postingScheme", "ONUS_TRANSFER");

        SubprocessResult bill = run("pmt_post_2", 1, "SG_BILL", "hld_bill_1", "ONUS_BILL", "acc_SP_UTIL");
        assertThat(bill.outcome()).isEqualTo("POSTED");
        assertThat(bill.facts())
                .containsEntry("journalId", "jnl_2")
                .containsEntry("coreJournalId", "core_jnl_2")
                .containsEntry("postingScheme", "ONUS_BILL");

        assertThat(CAPTURED_SCHEMES).containsExactly("ONUS_TRANSFER", "ONUS_BILL");
        assertThat(CAPTURED_KEYS).containsExactly(
                "pmt_post_1:pay-posting-v1:post:1",
                "pmt_post_2:pay-posting-v1:post:1");
    }

    @Test
    void replayUsesDeterministicIdempotencyKeyAndMapsNonImmediatePostingOutcomes() {
        run("pmt_post_replay", 1, "INTERNAL_TRANSFER", "hld_1", "ONUS_TRANSFER", "acc_R1");
        run("pmt_post_replay", 1, "INTERNAL_TRANSFER", "hld_1", "ONUS_TRANSFER", "acc_R1");
        assertThat(CAPTURED_KEYS).containsExactly(
                "pmt_post_replay:pay-posting-v1:post:1",
                "pmt_post_replay:pay-posting-v1:post:1");

        assertThat(run("pmt_post_sync", 1, "INTERNAL_TRANSFER", "hld_sync_pending", "ONUS_TRANSFER", "acc_R1").outcome())
                .isEqualTo("SYNC_PENDING");
        assertThat(run("pmt_post_cob", 1, "INTERNAL_TRANSFER", "hld_standin", "ONUS_TRANSFER", "acc_R1").outcome())
                .isEqualTo("STAND_IN_PENDING");
        assertThat(run("pmt_post_susp", 1, "INTERNAL_TRANSFER", "hld_suspense", "ONUS_TRANSFER", "acc_R1").outcome())
                .isEqualTo("SUSPENSE");
    }

    private SubprocessResult run(String paymentId, int occurrence, String paymentType,
                                 String holdId, String postingScheme, String creditorAccountId) {
        var kit = new SubprocessContractKit(engine);
        var env = new SubprocessEnvelope(paymentId, "uetr-" + paymentId, paymentType, "PWA", 1, occurrence, true);
        try {
            return kit.run("pay-posting-v1", paymentId + "-" + occurrence + "-" + POST_COUNTER.get(), env, Map.of(
                    "holdId", holdId,
                    "postingScheme", postingScheme,
                    "creditorAccountId", creditorAccountId));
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
