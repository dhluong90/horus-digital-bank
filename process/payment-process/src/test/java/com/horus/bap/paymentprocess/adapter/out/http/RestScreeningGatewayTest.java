package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDecision;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningDirection;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningRequest;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.web.client.RestClient;

/** Verifies {@link RestScreeningGateway} behavior for CLEAR, POSSIBLE_HIT, TRUE_HIT, 503, and timeout. */
class RestScreeningGatewayTest {

    record CapturedRequest(String path, String auth, String correlationId, String idempotencyKey, String tenantId, String body) {
    }

    @AfterEach
    void clearMdc() {
        MDC.remove(Correlation.MDC_KEY);
    }

    @Test
    void returnsClearPossibleHitTrueHitAndErrorFor503AndTimeout() throws IOException {
        List<CapturedRequest> captured = new CopyOnWriteArrayList<>();
        AtomicInteger nextStatus = new AtomicInteger(200);
        AtomicLong delayMs = new AtomicLong(0);
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/token", exchange -> {
            byte[] json = "{\"access_token\":\"screening-svc-token\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(json);
            }
        });
        server.createContext("/screening/v1/screen", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            var headers = exchange.getRequestHeaders();
            captured.add(new CapturedRequest(
                    exchange.getRequestURI().getPath(),
                    headers.getFirst("Authorization"),
                    headers.getFirst(Correlation.HEADER),
                    headers.getFirst("Idempotency-Key"),
                    headers.getFirst("X-Tenant-Id"),
                    requestBody));

            long sleep = delayMs.get();
            if (sleep > 0) {
                try {
                    Thread.sleep(sleep);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
            }

            int status = nextStatus.get();
            String reply;
            if (status == 503) {
                reply = "{\"type\":\"https://errors.horus.bank/screening/screening-unavailable\",\"title\":\"Unavailable\","
                        + "\"status\":503,\"code\":\"SCREENING_UNAVAILABLE\",\"detail\":\"Provider down\","
                        + "\"correlationId\":\"corr-1\"}";
                exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
            } else {
                if (requestBody.contains("TRUE_HIT")) {
                    reply = "{\"screeningRef\":\"SCR-000003\",\"status\":\"TRUE_HIT\",\"matchedList\":\"OFAC_SDN\","
                            + "\"score\":100,\"checkedAt\":\"2026-11-29T10:00:00Z\"}";
                } else if (requestBody.contains("POSSIBLE")) {
                    reply = "{\"screeningRef\":\"SCR-000002\",\"status\":\"POSSIBLE_HIT\",\"matchedList\":\"MAS_WATCHLIST\","
                            + "\"score\":75,\"checkedAt\":\"2026-11-29T10:00:00Z\"}";
                } else {
                    reply = "{\"screeningRef\":\"SCR-000001\",\"status\":\"CLEAR\",\"matchedList\":null,"
                            + "\"score\":0,\"checkedAt\":\"2026-11-29T10:00:00Z\"}";
                }
                exchange.getResponseHeaders().add("Content-Type", "application/json");
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            String base = "http://localhost:" + server.getAddress().getPort();
            DownstreamProperties props = new DownstreamProperties(
                    "http://unused", "http://unused", "http://unused", base,
                    base + "/token", "payment-process-svc", "secret",
                    Duration.ofSeconds(1), Duration.ofMillis(250));
            ServiceTokenProvider tokens = new ServiceTokenProvider(
                    props.tokenUri(), props.clientId(), props.clientSecret(), RestClient.builder(), Clock.systemUTC());
            RestScreeningGateway gateway = new RestScreeningGateway(RestClient.builder(), props, tokens);

            MDC.put(Correlation.MDC_KEY, "corr-screen-1");
            ScreeningDecision clear = gateway.screen("bank-a", "idem-clear-1", new ScreeningRequest(
                    "C-1001", ScreeningDirection.OUTBOUND, "ALICE TAN", "SG", "Invoice 1042",
                    Money.ofMinor("SGD", 20000)));
            assertThat(clear.status()).isEqualTo(ScreeningStatus.CLEAR);
            assertThat(clear.screeningRef()).isEqualTo("SCR-000001");
            assertThat(clear.matchedList()).isNull();
            assertThat(clear.score()).isZero();

            ScreeningDecision possible = gateway.screen("bank-a", "idem-poss-1", new ScreeningRequest(
                    "C-1001", ScreeningDirection.OUTBOUND, "POSSIBLE MATCH", "SG", null,
                    Money.ofMinor("SGD", 50000)));
            assertThat(possible.status()).isEqualTo(ScreeningStatus.POSSIBLE_HIT);
            assertThat(possible.matchedList()).isEqualTo("MAS_WATCHLIST");
            assertThat(possible.score()).isEqualTo(75);

            ScreeningDecision trueHit = gateway.screen("bank-a", "idem-hit-1", new ScreeningRequest(
                    "C-1001", ScreeningDirection.INBOUND, "TRUE_HIT ENTITY", "SG", null,
                    Money.ofMinor("SGD", 100000)));
            assertThat(trueHit.status()).isEqualTo(ScreeningStatus.TRUE_HIT);
            assertThat(trueHit.matchedList()).isEqualTo("OFAC_SDN");
            assertThat(trueHit.score()).isEqualTo(100);

            nextStatus.set(503);
            ScreeningDecision unavailable = gateway.screen("bank-a", "idem-503-1", new ScreeningRequest(
                    "C-1001", ScreeningDirection.OUTBOUND, "ALICE TAN", "SG", null,
                    Money.ofMinor("SGD", 20000)));
            assertThat(unavailable.status()).isEqualTo(ScreeningStatus.ERROR);
            assertThat(unavailable.reasonCode()).isEqualTo("SCREENING_UNAVAILABLE");

            nextStatus.set(200);
            delayMs.set(600);
            ScreeningDecision timedOut = gateway.screen("bank-a", "idem-timeout-1", new ScreeningRequest(
                    "C-1001", ScreeningDirection.OUTBOUND, "ALICE TAN", "SG", null,
                    Money.ofMinor("SGD", 20000)));
            assertThat(timedOut.status()).isEqualTo(ScreeningStatus.ERROR);
            assertThat(timedOut.reasonCode()).isEqualTo("SCREENING_UNAVAILABLE");

            assertThat(captured).hasSize(5);
            assertThat(captured.get(0).auth()).isEqualTo("Bearer screening-svc-token");
            assertThat(captured.get(0).correlationId()).isEqualTo("corr-screen-1");
            assertThat(captured.get(0).idempotencyKey()).isEqualTo("idem-clear-1");
            assertThat(captured.get(0).tenantId()).isEqualTo("bank-a");
            assertThat(captured.get(0).body()).contains("\"partyId\":\"C-1001\"", "\"direction\":\"OUTBOUND\"");
        } finally {
            server.stop(0);
        }
    }
}
