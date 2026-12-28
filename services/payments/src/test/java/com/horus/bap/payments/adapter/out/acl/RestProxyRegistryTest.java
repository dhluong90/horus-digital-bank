package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CustomerDirectory;
import com.horus.bap.payments.application.port.out.PaymentHub.HubDown;
import com.horus.bap.payments.application.port.out.ProxyRegistry.RegisterRefused;
import com.horus.bap.payments.application.port.out.ProxyRegistry.Registered;
import com.horus.bap.payments.domain.model.ProxyRegistration;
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
import tools.jackson.databind.json.JsonMapper;

/** The registry and customer adapters: what is sent, how the hub's refusals map, and that anything unclear fails closed. */
class RestProxyRegistryTest {

    private HttpServer server;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> sentKey = new AtomicReference<>();
    private final AtomicReference<String> sentBody = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private String serve(int status, String body) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            path.set(ex.getRequestMethod() + " " + ex.getRequestURI());
            sentKey.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            sentBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                ex.getResponseBody().write(bytes);
            }
            ex.close();
        });
        server.start();
        return "http://localhost:" + server.getAddress().getPort();
    }

    private static ServiceTokenProvider tokens() {
        return new ServiceTokenProvider(null, "payments-svc", null, RestClient.builder(), Clock.systemUTC());
    }

    private RestProxyRegistry registry(String url) {
        return new RestProxyRegistry(RestClient.builder(), url, Duration.ofMillis(500), Duration.ofMillis(500), tokens(),
                JsonMapper.builder().build());
    }

    private RestCustomerDirectory directory(String url) {
        return new RestCustomerDirectory(RestClient.builder(), url, Duration.ofMillis(500), Duration.ofMillis(500), tokens());
    }

    @Test
    void registersSatishsMobileAndReadsTheHubsAnswer() throws IOException {
        var out = registry(serve(201, """
                {"registrationId":"reg-1","proxyType":"MOBILE","proxyValue":"+6591234567","customerId":"C-1001",
                 "accountId":"100-200001-1","maskedName":"S***** K****","registeredAt":"2026-12-11T09:00:05Z"}"""))
                .register("bank-a", "prx-r-1", "C-1001", "100-200001-1", "Satish Kumar", "MOBILE", "+6591234567");
        assertThat(out).isEqualTo(new Registered("reg-1", "S***** K****", java.time.Instant.parse("2026-12-11T09:00:05Z")));
        assertThat(path.get()).isEqualTo("POST /hub/v1/proxy-registrations");
        assertThat(sentKey.get()).isEqualTo("prx-r-1");
        assertThat(sentBody.get()).contains("\"customerId\":\"C-1001\"").contains("\"accountHolderName\":\"Satish Kumar\"");
    }

    @Test
    void theHubsRefusalCodesAreCarriedThrough() throws IOException {
        var out = registry(serve(422, "{\"code\":\"PROXY_REGISTERED_AT_OTHER_BANK\",\"title\":\"x\",\"status\":422}"))
                .register("bank-a", "k", "C-1001", "a", "n", "MOBILE", "+6591234567");
        assertThat(out).isEqualTo(new RegisterRefused("PROXY_REGISTERED_AT_OTHER_BANK"));
    }

    @Test
    void anUnreadableRefusalIsAGenericRefusalAndAServerErrorIsHubDown() throws IOException {
        assertThat(registry(serve(422, "not json")).register("bank-a", "k", "C", "a", "n", "MOBILE", "+6591234567"))
                .isEqualTo(new RegisterRefused("PROXY_REGISTRATION_REFUSED"));
        stop();
        assertThatThrownBy(() -> registry(serve(503, "{}")).register("bank-a", "k", "C", "a", "n", "MOBILE", "+6591234567"))
                .isInstanceOf(HubDown.class).hasMessageNotContaining("+6591234567");
    }

    /** A key still in progress is "try again", not a refusal of the registration; a real conflict stays a refusal. */
    @Test
    void aKeyStillInProgressIsHubDownNotARefusalAndARealConflictStaysARefusal() throws IOException {
        assertThatThrownBy(() -> registry(serve(409, "{\"code\":\"IDEMPOTENCY_IN_FLIGHT\",\"status\":409}"))
                .register("bank-a", "prx-r-2", "C-1001", "100-200001-1", "Satish Kumar", "MOBILE", "+6591234567"))
                .isInstanceOf(HubDown.class).hasMessageNotContaining("+6591234567");
        stop();
        assertThat(registry(serve(409, "{\"code\":\"PROXY_ALREADY_REGISTERED\",\"status\":409}"))
                .register("bank-a", "prx-r-3", "C-1001", "100-200001-1", "Satish Kumar", "MOBILE", "+6591234567"))
                .isEqualTo(new RegisterRefused("PROXY_ALREADY_REGISTERED"));
    }

    @Test
    void anAnswerWithoutAnIdIsNotTrusted() throws IOException {
        assertThatThrownBy(() -> registry(serve(201, "{}")).register("bank-a", "k", "C", "a", "n", "MOBILE", "+6591234567"))
                .isInstanceOf(HubDown.class);
    }

    @Test
    void removeSendsTheCustomerAndTreatsAnUnknownRegistrationAsRemoved() throws IOException {
        registry(serve(204, "")).remove("bank-a", "prx-d-1", "C-1001", "reg-1");
        assertThat(path.get()).isEqualTo("DELETE /hub/v1/proxy-registrations/reg-1?customerId=C-1001");
        stop();
        registry(serve(404, "{\"code\":\"PROXY_REGISTRATION_NOT_FOUND\"}")).remove("bank-a", "k", "C-1001", "reg-1");
        stop();
        assertThatThrownBy(() -> registry(serve(500, "{}")).remove("bank-a", "k", "C-1001", "reg-1")).isInstanceOf(HubDown.class);
    }

    @Test
    void theCustomerDirectoryAnswersYesNoAndFailsClosed() throws IOException {
        assertThat(directory(serve(200, "{\"owned\":true}")).ownsProxy("bank-a", "C-1001", "MOBILE", "+6591234567")).isTrue();
        assertThat(path.get()).isEqualTo("POST /api/v1/parties/C-1001/proxy-ownership-checks");
        stop();
        assertThat(directory(serve(200, "{\"owned\":false}")).ownsProxy("bank-a", "C-1001", "MOBILE", "+6598887777")).isFalse();
        stop();
        assertThatThrownBy(() -> directory(serve(404, "{}")).ownsProxy("bank-a", "C-9", "MOBILE", "+6591234567"))
                .isInstanceOf(CustomerDirectory.Unavailable.class);
        stop();
        assertThatThrownBy(() -> directory(serve(200, "{}")).ownsProxy("bank-a", "C-1001", "MOBILE", "+6591234567"))
                .isInstanceOf(CustomerDirectory.Unavailable.class);
        stop();
        assertThat(directory(serve(200, "{\"fullName\":\"Satish Kumar\"}")).holderName("bank-a", "C-1001")).isEqualTo("Satish Kumar");
        stop();
        assertThatThrownBy(() -> directory(serve(200, "{}")).holderName("bank-a", "C-1001")).isInstanceOf(CustomerDirectory.Unavailable.class);
    }

    /** "No such customer" refuses a block; anything else is an outage, and an outage must not look like an unknown customer (#666). */
    @Test
    void onlyTheCustomerServicesOwnAnswerMeansThereIsNoSuchCustomer() throws IOException {
        assertThat(directory(serve(200, "{\"fullName\":\"Tan Wei Ming\"}")).findHolderName("bank-a", "C-1001")).contains("Tan Wei Ming");
        assertThat(path.get()).isEqualTo("GET /api/v1/parties/C-1001/payment-facts");
        stop();
        assertThat(directory(serve(404, "{\"code\":\"PARTY_NOT_FOUND\"}")).findHolderName("bank-a", "C-9999")).isEmpty();
        stop();
        for (int status : new int[] {404, 403, 500}) {
            assertThatThrownBy(() -> directory(serve(status, "{}")).findHolderName("bank-a", "C-1001"))
                    .isInstanceOf(CustomerDirectory.Unavailable.class);
            stop();
        }
    }

    /** The token call comes first. When it gets no answer the customer service counts as down, so an urgent block still starts (D-151). */
    @Test
    void aSilentTokenEndpointIsAnOutageOfTheCustomerServiceAndNotAWait() throws IOException {
        try (var silent = new java.net.ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress())) {
            var tokens = new ServiceTokenProvider("http://127.0.0.1:" + silent.getLocalPort() + "/token", "payments-svc", "s",
                    RestClient.builder(), Clock.systemUTC());
            var directory = new RestCustomerDirectory(RestClient.builder(), "http://127.0.0.1:1", Duration.ofSeconds(1), Duration.ofSeconds(1),
                    tokens);
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(8),
                    () -> assertThatThrownBy(() -> directory.findHolderName("bank-a", "C-1001")).isInstanceOf(CustomerDirectory.Unavailable.class));
        }
    }

    @Test
    void maskingKeepsOnlyTheLastDigits() {
        assertThat(ProxyRegistration.mask("MOBILE", "+6591234567")).isEqualTo("****4567");
        assertThat(ProxyRegistration.mask("NRIC", "S1234567D")).isEqualTo("S****67D");
    }
}
