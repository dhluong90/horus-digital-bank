package com.horus.bap.paymenthubacl.adapter.out.simulated;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** The link speaks the core simulator's control API (adapters/core-acl/api/simulator-control.yaml), for the caller's tenant. */
class RestSimulatedCoreLinkTest {

    HttpServer server;
    final List<String> requests = new CopyOnWriteArrayList<>();
    volatile int accountStatus = 200;
    volatile String account = """
            {"accountId":"100-200001-1","currency":"SGD","status":"ACTIVE","restrictions":[],"balanceMinor":500000,"availableMinor":400000}""";
    volatile int bookingStatus = 201;
    RestSimulatedCoreLink link;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/core/v1/simulator/accounts/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(ex.getRequestMethod() + " " + ex.getRequestURI().getPath() + " tenant=" + ex.getRequestHeaders().getFirst("X-Tenant-Id")
                    + (body.isEmpty() ? "" : " " + body));
            boolean get = "GET".equals(ex.getRequestMethod());
            byte[] out = (get ? account : "{}").getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(get ? accountStatus : bookingStatus, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        link = new RestSimulatedCoreLink(RestClient.builder(), base, Duration.ofSeconds(2),
                new ServiceTokenProvider("", null, null, RestClient.builder(), Clock.systemUTC()));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theFundsCheckReadsTheAvailableBalanceOfTheCallersTenant() {
        assertThat(link.checkFunds("bank-a", "100-200001-1", Money.ofMinor("SGD", 400_000))).isInstanceOf(SimulatedCoreLink.Sufficient.class);
        assertThat(link.checkFunds("bank-a", "100-200001-1", Money.ofMinor("SGD", 400_001)))
                .isEqualTo(new SimulatedCoreLink.Insufficient(400_000));
        assertThat(requests.getFirst()).isEqualTo("GET /core/v1/simulator/accounts/100-200001-1 tenant=bank-a");
    }

    @Test
    void aBlockedUnknownOrUnreachableAccountIsSaidSo() {
        account = account.replace("\"restrictions\":[]", "\"restrictions\":[\"DEBIT_BLOCKED\"]");
        assertThat(link.checkFunds("bank-a", "100-200001-1", Money.ofMinor("SGD", 1))).isInstanceOf(SimulatedCoreLink.Blocked.class);
        accountStatus = 404;
        assertThat(link.checkFunds("bank-a", "100-200001-1", Money.ofMinor("SGD", 1))).isInstanceOf(SimulatedCoreLink.NotChecked.class);
        accountStatus = 503;
        assertThat(link.checkFunds("bank-a", "100-200001-1", Money.ofMinor("SGD", 1))).isInstanceOf(SimulatedCoreLink.CoreUnreachable.class);
    }

    @Test
    void theAccountCheckSaysWhetherTheCoreKnowsTheCreditorAccountInThePaymentCurrency() {
        assertThat(link.checkAccount("bank-a", "100-200002-9", "SGD")).isEqualTo(SimulatedCoreLink.AccountCheck.KNOWN);
        assertThat(requests.getFirst()).isEqualTo("GET /core/v1/simulator/accounts/100-200002-9 tenant=bank-a");
        assertThat(link.checkAccount("bank-a", "100-200002-9", "USD")).isEqualTo(SimulatedCoreLink.AccountCheck.OTHER_CURRENCY);
        accountStatus = 404;
        assertThat(link.checkAccount("bank-a", "100-999999-9", "SGD")).isEqualTo(SimulatedCoreLink.AccountCheck.UNKNOWN);
        accountStatus = 503;
        assertThat(link.checkAccount("bank-a", "100-200002-9", "SGD")).isEqualTo(SimulatedCoreLink.AccountCheck.UNREACHABLE);
    }

    @Test
    void bookingsCarryTheReferenceAndAFailureThrowsSoTheHubRetries() {
        link.debit("bank-a", "100-200001-1", Money.ofMinor("SGD", 12_000), "HUB-20261209-000001", "HLD-000001");
        bookingStatus = 200; // already booked: fine
        link.credit("bank-a", "100-200001-1", Money.ofMinor("SGD", 12_000), "RTN-HUB-20261209-000001");
        assertThat(requests.subList(0, 2)).map(RestSimulatedCoreLinkTest::requestLine).containsExactly(
                "POST /core/v1/simulator/accounts/100-200001-1/bookings tenant=bank-a",
                "POST /core/v1/simulator/accounts/100-200001-1/bookings tenant=bank-a");
        // Bodies compared as JSON trees: key order is the serializer's business, not the contract's.
        assertThat(requests.subList(0, 2)).map(RestSimulatedCoreLinkTest::body).containsExactly(
                JSON.readTree("""
                        {"reference":"HUB-20261209-000001","direction":"DEBIT",
                         "amount":{"currency":"SGD","amountMinor":12000},"holdId":"HLD-000001"}"""),
                JSON.readTree("""
                        {"reference":"RTN-HUB-20261209-000001","direction":"CREDIT",
                         "amount":{"currency":"SGD","amountMinor":12000}}"""));
        bookingStatus = 409; // poison: the reference was booked with another body; dropped, not retried
        link.debit("bank-a", "100-200001-1", Money.ofMinor("SGD", 1), "HUB-20261209-000001", null);
        bookingStatus = 503;
        assertThatThrownBy(() -> link.credit("bank-a", "100-200001-1", Money.ofMinor("SGD", 1), "X")).isInstanceOf(RuntimeException.class);
    }

    static final ObjectMapper JSON = new ObjectMapper();

    /** Method, path and tenant of a recorded request, without its body. */
    static String requestLine(String recorded) {
        int brace = recorded.indexOf(" {");
        return brace < 0 ? recorded : recorded.substring(0, brace);
    }

    /** The recorded request body as a JSON tree. */
    static JsonNode body(String recorded) {
        return JSON.readTree(recorded.substring(recorded.indexOf(" {") + 1));
    }
}
