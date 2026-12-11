package com.horus.bap.paymentsbff.adapter.out.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** What the BFF sends to payments for a registration, and how payments' answers map. */
class RestProxyRegistrationsGatewayTest {

    static final String REG = "{\"registrationId\":\"ppr_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"proxyType\":\"MOBILE\",\"maskedProxy\":\"****4567\","
            + "\"accountId\":\"100-200001-1\",\"maskedName\":\"S***** K****\",\"registeredAt\":\"2026-12-11T09:12:45Z\",\"extra\":1}";

    private HttpServer server;
    private final AtomicReference<String> seen = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private RestProxyRegistrationsGateway answering(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            seen.set(ex.getRequestMethod() + " " + ex.getRequestURI() + " customer=" + ex.getRequestHeaders().getFirst("X-Customer-Id")
                    + " key=" + ex.getRequestHeaders().getFirst("Idempotency-Key") + " body=" + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                ex.getResponseBody().write(bytes);
            }
            ex.close();
        });
        server.start();
        return new RestProxyRegistrationsGateway(RestClient.builder().baseUrl("http://localhost:" + server.getAddress().getPort()).build(),
                JsonMapper.builder().build(), new ServiceTokenProvider(null, "c", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void registerSendsTheCustomerInTheHeaderAndTheTokenInTheBodyAndReadsTheMaskedAnswer() throws IOException {
        var out = answering(201, REG).register("bank-a", "C-1001", "k-1", "MOBILE", "+6591234567", "100-200001-1", "sut_x");
        assertThat(out.replayed()).isFalse();
        assertThat(out.registration().maskedProxy()).isEqualTo("****4567");
        assertThat(seen.get()).startsWith("POST /api/v1/proxy-registrations customer=C-1001 key=k-1").contains("\"stepUpToken\":\"sut_x\"");
    }

    @Test
    void a200IsAReplay() throws IOException {
        assertThat(answering(200, REG).register("bank-a", "C-1001", "k-1", "MOBILE", "+6591234567", "a", "t").replayed()).isTrue();
    }

    @Test
    void listAndRemoveGoToTheCustomersOwnRoutes() throws IOException {
        assertThat(answering(200, "{\"registrations\":[" + REG + "]}").list("bank-a", "C-1001")).hasSize(1);
        assertThat(seen.get()).startsWith("GET /api/v1/proxy-registrations customer=C-1001");
        stop();
        answering(204, "").remove("bank-a", "C-1001", "d-1", "ppr_1");
        assertThat(seen.get()).startsWith("DELETE /api/v1/proxy-registrations/ppr_1 customer=C-1001 key=d-1");
    }

    @Test
    void aKnownCodeIsARefusalAndAnythingElseIsUnavailable() throws IOException {
        assertThatThrownBy(() -> answering(409, "{\"code\":\"PROXY_ALREADY_REGISTERED\"}").register("bank-a", "C", "k", "MOBILE", "v", "a", "t"))
                .isInstanceOfSatisfying(PaymentProcess.Refused.class, r -> assertThat(r.code()).isEqualTo("PROXY_ALREADY_REGISTERED"));
        stop();
        assertThatThrownBy(() -> answering(503, "{\"code\":\"STEP_UP_UNAVAILABLE\"}").register("bank-a", "C", "k", "MOBILE", "v", "a", "t"))
                .isInstanceOf(PaymentProcess.Unavailable.class);
        stop();
        assertThatThrownBy(() -> answering(404, "{\"code\":\"PROXY_REGISTRATION_NOT_FOUND\"}").remove("bank-a", "C", "k", "ppr_1"))
                .isInstanceOfSatisfying(PaymentProcess.Refused.class, r -> assertThat(r.status()).isEqualTo(404));
    }
}
