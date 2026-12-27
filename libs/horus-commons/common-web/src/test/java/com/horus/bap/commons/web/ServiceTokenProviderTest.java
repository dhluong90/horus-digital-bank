package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** The token request names the scopes a provider is built for, so one client can hold a separate token per downstream. */
class ServiceTokenProviderTest {

    private HttpServer server;
    private final AtomicReference<String> form = new AtomicReference<>();
    private String tokenUri;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/token", ex -> {
            form.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = "{\"access_token\":\"tok\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        tokenUri = "http://127.0.0.1:" + server.getAddress().getPort() + "/token";
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void aProviderWithoutScopeAsksForTheClientDefaultsOnly() {
        var provider = new ServiceTokenProvider(tokenUri, "payments-svc", "s", RestClient.builder(), Clock.systemUTC());
        assertEquals("tok", provider.bearer().orElseThrow());
        assertFalse(form.get().contains("scope="), form.get());
    }

    /** The endpoint takes the connection and never answers: the caller gets an error soon, not a wait without end. */
    @Test
    void aSilentTokenEndpointIsAnErrorWithinSeconds() throws Exception {
        try (var silent = new java.net.ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress())) {
            var provider = new ServiceTokenProvider("http://127.0.0.1:" + silent.getLocalPort() + "/token", "payments-svc", "s",
                    RestClient.builder(), Clock.systemUTC());
            assertTimeoutPreemptively(Duration.ofSeconds(8), () -> assertThrows(RestClientException.class, provider::bearer));
        }
    }

    @Test
    void aProviderWithScopeAsksForExactlyThoseScopes() {
        var provider = new ServiceTokenProvider(tokenUri, "payments-svc", "s", "svc:iam.step-up.consume svc:on-behalf",
                RestClient.builder(), Clock.systemUTC());
        provider.bearer();
        assertTrue(form.get().contains("scope=svc%3Aiam.step-up.consume+svc%3Aon-behalf")
                || form.get().contains("scope=svc:iam.step-up.consume+svc:on-behalf")
                || form.get().contains("scope=svc:iam.step-up.consume%20svc:on-behalf"), form.get());
    }
}
