package com.horus.bap.payments.adapter.out.iam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The iam adapter fails closed: only iam's 200 or its own 4xx problem answer is an answer; everything else is Unavailable. */
class RestCustomerStepUpTest {

    private HttpServer server;
    private final AtomicReference<Map<String, String>> seen = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private RestCustomerStepUp iamAnswering(int status, String contentType, String body, long delayMillis) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/v1/step-ups/consume", ex -> {
            seen.set(Map.of("customer", String.valueOf(ex.getRequestHeaders().getFirst("X-Customer-Id")),
                    "tenant", String.valueOf(ex.getRequestHeaders().getFirst("X-Tenant-Id")),
                    "key", String.valueOf(ex.getRequestHeaders().getFirst("Idempotency-Key"))));
            try {
                Thread.sleep(delayMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", contentType);
            ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                ex.getResponseBody().write(bytes);
            }
            ex.close();
        });
        server.start();
        return adapter("http://localhost:" + server.getAddress().getPort());
    }

    private static RestCustomerStepUp adapter(String url) {
        return new RestCustomerStepUp(RestClient.builder(), url, Duration.ofMillis(500), Duration.ofMillis(500),
                new ServiceTokenProvider(null, "payments-svc", null, RestClient.builder(), Clock.systemUTC()), JsonMapper.builder().build());
    }

    private static CustomerStepUp.Outcome consume(RestCustomerStepUp iam) {
        return iam.consume("bank-a", "C-1001", "pay-sign-k1", "sut_x", "PAYMENT_ORDER_SIGN", Map.of("paymentId", "pmt_1"));
    }

    @Test
    void sendsTheOrdersCustomerInTheOnBehalfHeadersAndReadsTheAnswer() throws IOException {
        var iam = iamAnswering(200, "application/json",
                "{\"authorisationRef\":\"sup_01JZ00000000000000000000S2\",\"authMethod\":\"PASSKEY\",\"verifiedAt\":\"2026-12-11T09:00:00Z\"}", 0);
        assertThat(consume(iam)).isInstanceOf(Consumed.class);
        assertThat(seen.get()).containsEntry("customer", "C-1001").containsEntry("tenant", "bank-a").containsEntry("key", "pay-sign-k1");
    }

    @Test
    void aServerErrorIsUnavailable() throws IOException {
        var iam = iamAnswering(503, "application/problem+json", "{\"status\":503,\"code\":\"SERVICE_UNAVAILABLE\"}", 0);
        assertThatThrownBy(() -> consume(iam)).isInstanceOf(CustomerStepUp.Unavailable.class);
    }

    @Test
    void aRefusedServiceTokenIsUnavailableNotTheCustomersFault() throws IOException {
        var iam = iamAnswering(403, "application/problem+json", "{\"status\":403,\"code\":\"FORBIDDEN\"}", 0);
        assertThatThrownBy(() -> consume(iam)).isInstanceOf(CustomerStepUp.Unavailable.class);
    }

    @Test
    void aClientErrorWithoutIamsProblemCodeIsUnavailable() throws IOException {
        var iam = iamAnswering(404, "text/html", "<html>not found</html>", 0);
        assertThatThrownBy(() -> consume(iam)).isInstanceOf(CustomerStepUp.Unavailable.class);
    }

    @Test
    void aSuccessWithoutTheReferenceIsUnavailable() throws IOException {
        var iam = iamAnswering(200, "application/json", "{\"authMethod\":\"PASSKEY\"}", 0);
        assertThatThrownBy(() -> consume(iam)).isInstanceOf(CustomerStepUp.Unavailable.class);
    }

    @Test
    void aSlowIamTimesOutAsUnavailable() throws IOException {
        var iam = iamAnswering(200, "application/json", "{}", 2_000);
        assertThatThrownBy(() -> consume(iam)).isInstanceOf(CustomerStepUp.Unavailable.class);
    }

    @Test
    void anUnreachableIamIsUnavailable() throws IOException {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        var iam = adapter("http://localhost:" + port);
        assertThatThrownBy(() -> consume(iam)).isInstanceOf(CustomerStepUp.Unavailable.class);
    }
}
