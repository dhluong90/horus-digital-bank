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
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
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

    /** The callers wait together for one attempt, not one after the other for twenty. */
    @Test
    void manyCallersAtASilentTokenEndpointAllGetTheirErrorWithinOneWait() throws Exception {
        try (var silent = new java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress());
                var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var provider = new ServiceTokenProvider("http://127.0.0.1:" + silent.getLocalPort() + "/token", "payments-svc", "s",
                    RestClient.builder(), Clock.systemUTC());
            long start = System.nanoTime();
            var calls = new java.util.ArrayList<java.util.concurrent.Future<Long>>();
            for (int i = 0; i < 20; i++) {
                calls.add(pool.submit(() -> {
                    assertThrows(RestClientException.class, provider::bearer);
                    return Duration.ofNanos(System.nanoTime() - start).toMillis();
                }));
            }
            long slowest = 0;
            for (var call : calls) {
                slowest = Math.max(slowest, call.get());
            }
            assertTrue(slowest < 5_000, "the slowest caller waited " + slowest + " ms");
        }
    }

    /** A failed renewal is no outage while the held token is valid; after that the failure shows, and a pause later the endpoint is asked again. */
    @Test
    void aHeldTokenIsUsedUntilItExpiresWhenTheRenewalFails() {
        var now = new AtomicReference<>(Instant.parse("2026-12-27T01:00:00Z"));
        var clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return java.time.ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        var provider = new ServiceTokenProvider(tokenUri, "payments-svc", "s", RestClient.builder(), clock);
        assertEquals("tok", provider.bearer().orElseThrow());
        var asked = new java.util.concurrent.atomic.AtomicInteger();
        server.removeContext("/token");
        server.createContext("/token", ex -> {
            asked.incrementAndGet();
            ex.sendResponseHeaders(503, -1);
            ex.close();
        });

        now.updateAndGet(t -> t.plusSeconds(290)); // inside the last 20 seconds of 300
        assertEquals("tok", provider.bearer().orElseThrow());
        assertEquals("tok", provider.bearer().orElseThrow());
        assertEquals(1, asked.get(), "asked again during the pause");

        now.updateAndGet(t -> t.plusSeconds(10));
        assertThrows(RestClientException.class, provider::bearer);
        assertThrows(RestClientException.class, provider::bearer);
        assertEquals(2, asked.get(), "asked again during the pause");
        now.updateAndGet(t -> t.plusSeconds(2));
        assertThrows(RestClientException.class, provider::bearer);
        assertEquals(3, asked.get());
    }

    @Test
    void bothLimitsAreSettings() {
        assertEquals(new ServiceTokenLimits(Duration.ofSeconds(1), Duration.ofSeconds(3)), ServiceTokenLimits.from(new MockEnvironment()));
        var set = new MockEnvironment().withProperty("horus.service-token.connect-timeout", "PT0.5S")
                .withProperty("horus.service-token.read-timeout", "PT2S");
        assertEquals(new ServiceTokenLimits(Duration.ofMillis(500), Duration.ofSeconds(2)), ServiceTokenLimits.from(set));
        assertThrows(IllegalArgumentException.class, () -> new ServiceTokenLimits(Duration.ZERO, Duration.ofSeconds(1)));
    }
}
