package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.FraudGateway.Risk;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.ProxyPayee;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** The two calls that send a PayNow payee to the fraud adapter (#717): the read of the proxy at payments, and the assessment by scheme and value. */
class PayeeRestAdaptersTest {

    static final String MOBILE = "+6591234567";
    final List<String> bodies = new CopyOnWriteArrayList<>();
    final List<String> paths = new CopyOnWriteArrayList<>();
    HttpServer server;
    DownstreamProperties props;
    ServiceTokenProvider tokens;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/token", ex -> reply(ex, 200, "{\"access_token\":\"t\",\"expires_in\":300}"));
        server.createContext("/fraud/v1/payee-risk-assessments", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            reply(ex, 200, "{\"score\":7,\"muleListed\":false,\"signals\":[]}");
        });
        server.createContext("/api/v1/proxy-lookups/", ex -> {
            paths.add(ex.getRequestURI().getPath());
            if (ex.getRequestURI().getPath().contains("pxl_unknown")) {
                reply(ex, 404, "{\"status\":404,\"code\":\"PROXY_LOOKUP_NOT_FOUND\"}");
            } else {
                reply(ex, 200, "{\"lookupId\":\"pxl_1\",\"tenantId\":\"bank-a\",\"partyId\":\"C-1001\",\"status\":\"CONFIRMED\","
                        + "\"scheme\":\"MOBILE\",\"value\":\"" + MOBILE + "\",\"bankCode\":null}");
            }
        });
        server.start();
        String base = "http://localhost:" + server.getAddress().getPort();
        props = new DownstreamProperties(base, "http://unused", "http://unused", base + "/token", "payment-process-svc", "secret",
                Duration.ofSeconds(1), Duration.ofMillis(500));
        tokens = new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(), RestClient.builder(), Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private static void reply(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", status >= 400 ? "application/problem+json" : "application/json");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    @Test
    void aProxyIsSentWithItsOwnSchemeAndValueAndNoAccount() {
        RestFraudGateway fraud = new RestFraudGateway(RestClient.builder(), "http://localhost:" + server.getAddress().getPort(), props, tokens);
        Risk risk = fraud.assessPayee("bank-a", "pmt_1:scam:assess:1", "C-1001", "MOBILE", MOBILE, null, Money.ofMinor("SGD", 50000));
        assertThat(risk.score()).isEqualTo(7);
        assertThat(bodies).hasSize(1);
        assertThat(bodies.get(0)).contains("\"scheme\":\"MOBILE\"").contains("\"value\":\"" + MOBILE + "\"").doesNotContain("ACCOUNT");
    }

    @Test
    void aBillerIsSentAsABillerCode() {
        RestFraudGateway fraud = new RestFraudGateway(RestClient.builder(), "http://localhost:" + server.getAddress().getPort(), props, tokens);
        fraud.assessPayee("bank-a", "pmt_2:scam:assess:1", "C-1001", "BILLER", "SP-SERVICES", null, Money.ofMinor("SGD", 12000));
        assertThat(bodies.get(0)).contains("\"scheme\":\"BILLER\"").contains("\"value\":\"SP-SERVICES\"");
    }

    @Test
    void thePayeeOfALookupIsReadFromPaymentsAndNeverPrintsItsValue() {
        RestPaymentsGateway payments = new RestPaymentsGateway(RestClient.builder(), props, tokens);
        Optional<ProxyPayee> payee = payments.proxyPayee("bank-a", "pxl_1");
        assertThat(paths).containsExactly("/api/v1/proxy-lookups/pxl_1/payee");
        assertThat(payee).isPresent();
        assertThat(payee.get().scheme()).isEqualTo("MOBILE");
        assertThat(payee.get().value()).isEqualTo(MOBILE);
        assertThat(payee.get().toString()).doesNotContain(MOBILE);
        assertThat(payments.proxyPayee("bank-a", "pxl_unknown")).isEmpty();
    }
}
