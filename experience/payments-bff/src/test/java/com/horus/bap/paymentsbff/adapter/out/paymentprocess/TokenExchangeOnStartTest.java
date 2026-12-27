package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.keycloak.KeycloakTokenExchange;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.TokenExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * ADR-0011 on the BFF side. Satish Kumar pays S$200.00 to his Savings: the start call goes out with the token Keycloak issued for
 * the exchange and nothing else, and when the exchange fails nothing is sent to payment-process.
 */
class TokenExchangeOnStartTest {

    static final Start TRANSFER = new Start("OWN_TRANSFER", "100-200001-1", "100-200002-9", null, Money.ofMinor("SGD", 20000), "Top up savings", null);

    private HttpServer keycloak;
    private HttpServer process;
    private final List<String> exchangeForms = new ArrayList<>();
    private final List<String> processCalls = new ArrayList<>();
    private final List<String> processBodies = new ArrayList<>();

    @BeforeEach
    void satishIsSignedIn() {
        var jwt = Jwt.withTokenValue("satish-access-token").header("alg", "none").claim("sub", "u-satish").claim("azp", "customer-pwa").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void stop() {
        SecurityContextHolder.clearContext();
        if (keycloak != null) {
            keycloak.stop(0);
        }
        if (process != null) {
            process.stop(0);
        }
    }

    private String keycloakAnswering(int status, String body) throws IOException {
        keycloak = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        keycloak.createContext("/token", ex -> {
            exchangeForms.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(ex, status, body);
        });
        keycloak.start();
        return "http://localhost:" + keycloak.getAddress().getPort() + "/token";
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    /** What payment-process answers to every call. */
    private String answer = "{\"paymentId\":\"pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"status\":\"PENDING\"}";

    private RestPaymentProcess adapter(String tokenUri) throws IOException {
        process = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        process.createContext("/", ex -> {
            processBodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            processCalls.add(ex.getRequestMethod() + " " + ex.getRequestURI() + " auth=" + ex.getRequestHeaders().getFirst("Authorization")
                    + " customer=" + ex.getRequestHeaders().getFirst("X-Customer-Id") + " tenant=" + ex.getRequestHeaders().getFirst("X-Tenant-Id"));
            reply(ex, 202, answer);
        });
        process.start();
        var json = JsonMapper.builder().build();
        var factory = new JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(1)).build());
        factory.setReadTimeout(Duration.ofMillis(300));
        var exchange = new KeycloakTokenExchange(RestClient.builder().requestFactory(factory).build(), json, tokenUri, "payments-bff-svc",
                "demo-secret", "payment-process", "svc:payment.start tenant");
        return new RestPaymentProcess(RestClient.builder().baseUrl("http://localhost:" + process.getAddress().getPort()).build(), json,
                new ServiceTokenProvider(null, "payments-bff-svc", null, RestClient.builder(), Clock.systemUTC()), exchange, 2,
                java.util.Map.of("customer-pwa", "WEB", "customer-mobile", "MOBILE"), "svc:payment.duplicate-answer tenant");
    }

    @Test
    void theStartCallCarriesOnlyTheExchangedTokenAndNoCustomerHeaders() throws IOException {
        var started = adapter(keycloakAnswering(200, "{\"access_token\":\"exchanged-60s\",\"expires_in\":60}"))
                .start("bank-a", "C-1001", "k-1", TRANSFER);

        assertThat(started.paymentId()).startsWith("pmt_");
        assertThat(processCalls).containsExactly("POST /process/v1/payments auth=Bearer exchanged-60s customer=null tenant=null");
        assertThat(exchangeForms.getFirst()).contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Atoken-exchange",
                "subject_token=satish-access-token", "audience=payment-process", "scope=svc%3Apayment.start+tenant");
    }

    private static void signedInOn(String client) {
        var jwt = Jwt.withTokenValue("satish-access-token").header("alg", "none").claim("sub", "u-satish").claim("azp", client).build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @Test
    void theChannelIsDerivedFromTheClientOfTheCustomerTokenAndSentOnEveryStart() throws IOException {
        var adapter = adapter(keycloakAnswering(200, "{\"access_token\":\"exchanged-60s\",\"expires_in\":60}"));
        // Satish signs in with the web app: WEB. The same customer on the mobile app: MOBILE.
        adapter.start("bank-a", "C-1001", "k-w", TRANSFER);
        signedInOn("customer-mobile");
        adapter.start("bank-a", "C-1001", "k-m", TRANSFER);

        assertThat(processBodies.get(0)).contains("\"channel\":\"WEB\"");
        assertThat(processBodies.get(1)).contains("\"channel\":\"MOBILE\"");
    }

    @Test
    void aClientWithNoChannelCannotStartAPaymentAndNothingIsCalled() throws IOException {
        var adapter = adapter(keycloakAnswering(200, "{\"access_token\":\"exchanged-60s\",\"expires_in\":60}"));
        signedInOn("some-other-client");
        assertThatThrownBy(() -> adapter.start("bank-a", "C-1001", "k-x", TRANSFER)).isInstanceOfSatisfying(Refused.class, e -> {
            assertThat(e.status()).isEqualTo(403);
            assertThat(e.code()).isEqualTo("CHANNEL_NOT_ALLOWED");
        });
        assertThat(processCalls).isEmpty();
        assertThat(exchangeForms).isEmpty();
    }

    @Test
    void whenKeycloakRefusesTheExchangeNothingIsStartedAndTheAnswerIs502() throws IOException {
        var adapter = adapter(keycloakAnswering(400, "{\"error\":\"access_denied\",\"error_description\":\"secret detail\"}"));
        assertThatThrownBy(() -> adapter.start("bank-a", "C-1001", "k-2", TRANSFER)).isInstanceOfSatisfying(Refused.class, e -> {
            assertThat(e.status()).isEqualTo(502);
            assertThat(e.getMessage()).doesNotContain("secret", "access_denied");
        });
        assertThat(processCalls).isEmpty();
    }

    @Test
    void whenKeycloakFailsOrIsDownNothingIsStartedAndTheAnswerIs503WithRetryAfter() throws IOException {
        var adapter = adapter(keycloakAnswering(500, "{}"));
        assertThatThrownBy(() -> adapter.start("bank-a", "C-1001", "k-3", TRANSFER)).isInstanceOfSatisfying(Refused.class, e -> {
            assertThat(e.status()).isEqualTo(503);
            assertThat(e.retryAfterSeconds()).isEqualTo(2);
        });
        keycloak.stop(0);
        assertThatThrownBy(() -> adapter(keycloak == null ? "" : "http://localhost:1/token").start("bank-a", "C-1001", "k-4", TRANSFER))
                .isInstanceOfSatisfying(Refused.class, e -> assertThat(e.status()).isEqualTo(503));
        assertThat(processCalls).isEmpty();
    }

    @Test
    void aSlowKeycloakTimesOutAndNothingIsStarted() throws IOException {
        keycloak = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        keycloak.createContext("/token", ex -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            reply(ex, 200, "{\"access_token\":\"too-late\"}");
        });
        keycloak.start();
        var adapter = adapter("http://localhost:" + keycloak.getAddress().getPort() + "/token");
        assertThatThrownBy(() -> adapter.start("bank-a", "C-1001", "k-5", TRANSFER)).isInstanceOfSatisfying(Refused.class,
                e -> assertThat(e.status()).isEqualTo(503));
        assertThat(processCalls).isEmpty();
    }

    @Test
    void noSignedInCustomerMeansNoExchangeAndNoCall() throws IOException {
        SecurityContextHolder.clearContext();
        var adapter = adapter(keycloakAnswering(200, "{\"access_token\":\"x\"}"));
        assertThatThrownBy(() -> adapter.start("bank-a", "C-1001", "k-6", TRANSFER)).isInstanceOf(Refused.class);
        assertThat(exchangeForms).isEmpty();
        assertThat(processCalls).isEmpty();
    }

    @Test
    void anIdentityProviderErrorNeverShowsTheTokenInTheExceptionText() throws IOException {
        var exchange = new KeycloakTokenExchange(RestClient.builder().build(), JsonMapper.builder().build(),
                keycloakAnswering(400, "{\"error\":\"invalid_grant\"}"), "payments-bff-svc", "demo-secret", "payment-process", "svc:payment.start");
        assertThatThrownBy(() -> exchange.exchange("satish-access-token")).isInstanceOf(TokenExchange.Refused.class)
                .hasMessageNotContaining("satish-access-token").hasMessageContaining("invalid_grant");
    }

    @Test
    void theDuplicateAnswerAsksForItsOwnScopeAndCarriesOnlyTheExchangedToken() throws IOException {
        adapter(keycloakAnswering(200, "{\"access_token\":\"exchanged-60s\",\"expires_in\":60}"))
                .answerDuplicate("bank-a", "C-1001", "k-d", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA", false);

        assertThat(processCalls).containsExactly(
                "POST /process/v1/payments/pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA/duplicate-answer auth=Bearer exchanged-60s customer=null tenant=null");
        assertThat(processBodies.getFirst()).isEqualTo("{\"confirmed\":false}");
        assertThat(exchangeForms.getFirst()).contains("audience=payment-process", "scope=svc%3Apayment.duplicate-answer+tenant")
                .doesNotContain("svc%3Apayment.start");
    }

    @Test
    void aPaymentToConfirmKeepsItsAccountsPayeeAndTimeAndARowWithoutATimeIsLeftOut() throws IOException {
        answer = """
                {"data":[],"toConfirm":[{"paymentId":"pmt_1","paymentType":"SG_P2P","instructedAmount":{"currency":"SGD","amountMinor":25000},
                "debtorAccountId":"100-200001-1","payeeNameMasked":"T** M** L***","payeeId":"pay_1","createdAt":"2026-12-28T02:10:00Z",
                "confirmBy":"2026-12-28T04:10:00Z","state":"WAITING","later":"ignored"},
                {"paymentId":"pmt_2","paymentType":"SG_P2P","instructedAmount":{"currency":"SGD","amountMinor":100},"state":"WAITING"}]}""";
        var found = adapter(keycloakAnswering(200, "{\"access_token\":\"exchanged-60s\",\"expires_in\":60}")).listHeld("bank-a", "C-1001");

        assertThat(found.held()).isEmpty();
        assertThat(found.toConfirm()).singleElement().satisfies(p -> {
            assertThat(p.paymentId()).isEqualTo("pmt_1");
            assertThat(p.fromAccountId()).isEqualTo("100-200001-1");
            assertThat(p.payeeId()).isEqualTo("pay_1");
            assertThat(p.payeeNameMasked()).isEqualTo("T** M** L***");
            assertThat(p.confirmBy()).isEqualTo(java.time.Instant.parse("2026-12-28T04:10:00Z"));
            assertThat(p.state()).isEqualTo("WAITING");
        });
    }

    @Test
    void theHeldPaymentsReadCarriesOnlyTheExchangedTokenAndAsksForTheReadScopeOnly() throws IOException {
        var held = adapter(keycloakAnswering(200, "{\"access_token\":\"exchanged-60s\",\"expires_in\":60}")).listHeld("bank-a", "C-1001");

        assertThat(held).isEqualTo(com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer.NONE);
        assertThat(processCalls).containsExactly("GET /process/v1/payments/held auth=Bearer exchanged-60s customer=null tenant=null");
        assertThat(exchangeForms.getFirst()).contains("audience=payment-process", "scope=svc%3Apayment.read+tenant")
                .doesNotContain("svc%3Apayment.start", "duplicate-answer");
    }

    @Test
    void whenKeycloakRefusesTheExchangeNothingIsListedAndTheServiceTokenIsNeverUsed() throws IOException {
        var adapter = adapter(keycloakAnswering(400, "{\"error\":\"access_denied\"}"));
        assertThatThrownBy(() -> adapter.listHeld("bank-a", "C-1001"))
                .isInstanceOfSatisfying(Refused.class, e -> assertThat(e.status()).isEqualTo(502));
        assertThat(processCalls).isEmpty();
    }

    @Test
    void whenKeycloakRefusesTheExchangeTheAnswerIsNotSentAndNeverFallsBackToTheServiceToken() throws IOException {
        var adapter = adapter(keycloakAnswering(400, "{\"error\":\"access_denied\"}"));
        assertThatThrownBy(() -> adapter.answerDuplicate("bank-a", "C-1001", "k-e", "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA", true))
                .isInstanceOfSatisfying(Refused.class, e -> assertThat(e.status()).isEqualTo(502));
        assertThat(processCalls).isEmpty();
    }
}
