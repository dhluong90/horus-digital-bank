package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/**
 * Account ownership read from the core's account facts at {@code payments} (#355, #393). Satish (C-1001) owns 100-200001-1;
 * Rohan (C-1002) owns 100-300001-5, as in the simulated core and the customer seed.
 */
class RestAccountDirectoryTest {

    HttpServer server;
    RestAccountDirectory directory;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/token", ex -> reply(ex, 200, "{\"access_token\":\"svc-token\",\"expires_in\":300}"));
        server.createContext("/api/v1/accounts/", ex -> {
            String path = ex.getRequestURI().getPath();
            switch (path) {
                case "/api/v1/accounts/100-200001-1/facts" -> reply(ex, 200, facts("100-200001-1", "\"C-1001\""));
                case "/api/v1/accounts/100-300001-5/facts" -> reply(ex, 200, facts("100-300001-5", "\"C-1002\""));
                case "/api/v1/accounts/100-400001-1/facts" -> reply(ex, 200, facts("100-400001-1", "\"\""));
                case "/api/v1/accounts/100-400002-1/facts" -> reply(ex, 200, facts("100-400002-1", "\"  \""));
                case "/api/v1/accounts/100-400003-1/facts" -> reply(ex, 200, facts("100-400003-1", "null"));
                case "/api/v1/accounts/100-500000-1/facts" -> reply(ex, 503,
                        "{\"type\":\"about:blank\",\"title\":\"Core unavailable\",\"status\":503,\"code\":\"CORE_UNAVAILABLE\"}");
                default -> reply(ex, 404,
                        "{\"type\":\"about:blank\",\"title\":\"Not found\",\"status\":404,\"code\":\"ACCOUNT_NOT_FOUND\"}");
            }
        });
        server.start();
        String base = "http://localhost:" + server.getAddress().getPort();
        DownstreamProperties props = new DownstreamProperties(base, base, base + "/token", "payment-process-svc",
                "secret", Duration.ofSeconds(2), Duration.ofSeconds(5));
        ServiceTokenProvider tokens = new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(),
                RestClient.builder(), Clock.systemUTC());
        directory = new RestAccountDirectory(new RestAccountFactsGateway(RestClient.builder(), props, tokens));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theCustomersOwnAccountIsOwned() {
        assertThat(directory.ownedAccount("bank-a", "C-1001", "100-200001-1"))
                .hasValueSatisfying(a -> assertThat(a.currency()).isEqualTo("SGD"));
    }

    @Test
    void anAccountOwnedByAnotherCustomerIsNotOwned() {
        assertThat(directory.ownedAccount("bank-a", "C-1001", "100-300001-5")).isEmpty();
        assertThat(directory.ownedAccount("bank-a", "C-1002", "100-300001-5")).isPresent();
    }

    @Test
    void aBlankOrMissingOwnerOnEitherSideIsNeverAMatch() {
        assertThat(directory.ownedAccount("bank-a", "", "100-400001-1")).as("blank owner and blank caller").isEmpty();
        assertThat(directory.ownedAccount("bank-a", "C-1001", "100-400001-1")).as("blank owner").isEmpty();
        assertThat(directory.ownedAccount("bank-a", "  ", "100-400002-1")).as("whitespace owner and caller").isEmpty();
        assertThat(directory.ownedAccount("bank-a", null, "100-400003-1")).as("null owner and caller").isEmpty();
        assertThat(directory.ownedAccount("bank-a", " ", "100-200001-1")).as("blank caller").isEmpty();
    }

    @Test
    void anAccountTheCoreDoesNotKnowIsNotOwned() {
        assertThat(directory.ownedAccount("bank-a", "C-1001", "100-999999-9")).isEmpty();
    }

    @Test
    void aCoreThatDoesNotAnswerFailsClosedAsUnavailable() {
        assertThatThrownBy(() -> directory.ownedAccount("bank-a", "C-1001", "100-500000-1"))
                .isInstanceOf(DownstreamUnavailableException.class);
    }

    private static String facts(String accountId, String partyJson) {
        return "{\"accountId\":\"" + accountId + "\",\"partyId\":" + partyJson + ",\"currency\":\"SGD\",\"status\":\"ACTIVE\","
                + "\"productCode\":\"EVERYDAY\",\"restrictions\":[]}";
    }

    private static void reply(HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
