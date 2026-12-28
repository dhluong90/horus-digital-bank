package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Releasing the hold of order pmt-1: "nothing left to release" ends the call, a key still in progress is tried again. */
class RestCoreHoldsTest {

    private HttpServer server;
    private final AtomicReference<String> sentKey = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private RestCoreHolds holds(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            sentKey.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                ex.getResponseBody().write(bytes);
            }
            ex.close();
        });
        server.start();
        return new RestCoreHolds(RestClient.builder(), "http://localhost:" + server.getAddress().getPort(), Duration.ofMillis(500),
                Duration.ofMillis(500), new ServiceTokenProvider(null, "payments-svc", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void aHoldThatIsGoneOrConsumedEndsTheReleaseWithoutAnError() throws IOException {
        assertThatCode(() -> holds(404, "{\"code\":\"CORE_HOLD_NOT_FOUND\"}").release("bank-a", "hold-1", "pmt-1")).doesNotThrowAnyException();
        assertThat(sentKey.get()).isEqualTo("release:hold-1");
        stop();
        assertThatCode(() -> holds(409, "{\"code\":\"CORE_HOLD_CONSUMED\"}").release("bank-a", "hold-1", "pmt-1")).doesNotThrowAnyException();
    }

    @Test
    void aKeyStillInProgressIsNotReadAsNothingToRelease() throws IOException {
        assertThatThrownBy(() -> holds(409, "{\"code\":\"IDEMPOTENCY_IN_FLIGHT\",\"status\":409}").release("bank-a", "hold-1", "pmt-1"))
                .isInstanceOf(RestClientResponseException.class);
    }

    /** Only the code field counts: a 409 that merely mentions the words in its text is still "consumed". */
    @Test
    void aConsumedHoldWhoseTextMentionsTheKeyIsStillNothingToRelease() throws IOException {
        assertThatCode(() -> holds(409, "{\"code\":\"CORE_HOLD_CONSUMED\",\"detail\":\"not IDEMPOTENCY_IN_FLIGHT\"}")
                .release("bank-a", "hold-1", "pmt-1")).doesNotThrowAnyException();
    }
}
