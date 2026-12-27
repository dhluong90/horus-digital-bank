package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Exceeded;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.SendCheck;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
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
import org.springframework.web.client.RestClientResponseException;

/** #628: how the limits behind a refusal are read from payments, and that a payments that cannot say never means "no limit". */
class RestLimitPositionTest {

    private final AtomicReference<String> query = new AtomicReference<>();
    private volatile int status = 200;
    private volatile String reply;
    private HttpServer server;
    private RestOrdersV2Gateway gateway;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", x -> {
            boolean token = x.getRequestURI().getPath().equals("/token");
            byte[] body = (token ? "{\"access_token\":\"t\",\"expires_in\":300}" : reply).getBytes(StandardCharsets.UTF_8);
            if (!token) {
                query.set(x.getRequestURI().toString());
            }
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(token ? 200 : status, body.length);
            x.getResponseBody().write(body);
            x.close();
        });
        server.start();
        String base = "http://localhost:" + server.getAddress().getPort();
        DownstreamProperties props = new DownstreamProperties(base, "http://unused", "http://unused", base + "/token", "payment-process-svc",
                "secret", Duration.ofSeconds(1), Duration.ofSeconds(1));
        gateway = new RestOrdersV2Gateway(RestClient.builder(), props, new ServiceTokenProvider(props.tokenUri(), props.clientId(),
                props.clientSecret(), RestClient.builder(), Clock.systemUTC()));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theLimitsOfTheChannelAreRead() {
        reply = """
                {"partyId":"C-1001","reservedTotal":{"currency":"SGD","amountMinor":138500},
                 "limits":{"bankDaily":{"currency":"SGD","amountMinor":500000},"bankPerPayment":{"currency":"SGD","amountMinor":20000}}}""";

        assertThat(gateway.limitPosition("bank-a", "C-1001", "SG_FAST", "SGD", "MOBILE")).contains(new LimitPosition(
                Money.ofMinor("SGD", 138_500), Money.ofMinor("SGD", 500_000), Money.ofMinor("SGD", 20_000), null));
        assertThat(query.get()).isEqualTo("/api/v1/limit-counters?partyId=C-1001&limitType=SG_FAST&currency=SGD&channel=MOBILE");
    }

    @Test
    void anOlderPaymentsOrAnOutageLeavesTheLimitsUnknown() {
        reply = "{\"reservedTotal\":{\"currency\":\"SGD\",\"amountMinor\":0}}";
        assertThat(gateway.limitPosition("bank-a", "C-1001", "SG_FAST", "SGD", null)).isEmpty();
        assertThat(query.get()).doesNotContain("channel");
        status = 503;
        assertThat(gateway.limitPosition("bank-a", "C-1001", "SG_FAST", "SGD", null)).isEmpty();
        status = 403;
        assertThat(gateway.limitPosition("bank-a", "C-1001", "SG_FAST", "SGD", null)).isEmpty();
    }

    /** #716: the check before sending never reads a missing answer as "it fits". */
    @Test
    void theCheckBeforeSendingIsStrict() {
        reply = "{\"paymentId\":\"pmt_1\",\"fitsLimits\":true,\"countedToday\":{\"currency\":\"SGD\",\"amountMinor\":100000}}";
        assertThat(gateway.checkBeforeSending("bank-a", "pmt_1", "lim_1", "MOBILE")).isEqualTo(new SendCheck(true, null, Money.ofMinor("SGD", 100_000), null));
        assertThat(query.get()).isEqualTo("/api/v2/payment-orders/pmt_1/send-check?limitReservationId=lim_1&channel=MOBILE");
        for (String incomplete : new String[] {"{}", "{\"fitsLimits\":true}", "{\"countedToday\":{\"currency\":\"SGD\",\"amountMinor\":1}}"}) {
            reply = incomplete;
            assertThatThrownBy(() -> gateway.checkBeforeSending("bank-a", "pmt_1", "lim_1", null)).isInstanceOf(DownstreamUnavailableException.class);
        }
        status = 503;
        assertThatThrownBy(() -> gateway.checkBeforeSending("bank-a", "pmt_1", "lim_1", null)).isInstanceOf(DownstreamUnavailableException.class);
        status = 409;
        assertThatThrownBy(() -> gateway.checkBeforeSending("bank-a", "pmt_1", "lim_1", null)).isInstanceOf(RestClientResponseException.class);
    }

    @Test
    void theViolationTellsALimitForOnePaymentFromTheDay() {
        status = 422;
        reply = """
                {"code":"LIMIT_EXCEEDED","detail":"over","violations":[{"field":"amount","code":"PER_PAYMENT_LIMIT_EXCEEDED","message":"over"}]}""";
        assertThat(reserve()).isEqualTo(new Exceeded("PER_PAYMENT_LIMIT_EXCEEDED", "over"));
        reply = "{\"code\":\"LIMIT_EXCEEDED\",\"detail\":\"over\"}";
        assertThat(reserve()).isEqualTo(new Exceeded("LIMIT_EXCEEDED", "over"));
    }

    private Object reserve() {
        return gateway.reserveLimit("bank-a", "k", "C-1001", "SG_FAST", "pmt_1", Money.ofMinor("SGD", 21_000), Money.ofMinor("SGD", 20_000_000),
                "MOBILE");
    }
}
