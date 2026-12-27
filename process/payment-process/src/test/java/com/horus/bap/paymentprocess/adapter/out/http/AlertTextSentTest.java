package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters;
import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import com.horus.bap.paymentprocess.application.service.AlertNotifier;
import com.horus.bap.paymentprocess.config.AlertNotifyProperties;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What leaves payment-process for the notification service, byte for byte, with the texts of {@code application.yml}: a phone's lock screen
 * and an email are read by others too, so the message holds no amount and no name.
 */
class AlertTextSentTest {

    static final JsonMapper JSON = JsonMapper.builder().build();

    final List<String> bodies = new CopyOnWriteArrayList<>();
    HttpServer customer;
    AlertNotifyProperties props;
    AlertNotifier notifier;

    @BeforeEach
    void setUp() throws Exception {
        customer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        customer.createContext("/api/v1/alerts", x -> {
            bodies.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] answer = "{\"alertId\":\"alt_1\",\"status\":\"SENT\"}".getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(201, answer.length);
            x.getResponseBody().write(answer);
            x.close();
        });
        customer.start();
        var env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml")).forEach(env.getPropertySources()::addLast);
        props = Binder.get(env).bind("payment-process.alert-notify", AlertNotifyProperties.class).get();
        Map<String, AlertNotifier.Route> routes = new HashMap<>();
        props.kinds().forEach((k, r) -> routes.put(k, new AlertNotifier.Route(r.enabled(), r.channel(), r.template(), r.text())));
        var gateway = new RestCustomerGateway(RestClient.builder(), new DownstreamProperties("http://unused",
                "http://127.0.0.1:" + customer.getAddress().getPort(), null, "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5)),
                new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC()));
        notifier = new AlertNotifier(gateway, new AlertNotices() {
            @Override
            public boolean told(String tenantId, String eventId) {
                return false;
            }

            @Override
            public void markTold(String tenantId, String eventId, String alertId, String kind) {
            }
        }, JSON, routes, new AlertDeadLetters() {
            @Override
            public void park(String tenantId, String eventId, String kind, String reason) {
                throw new AssertionError(reason);
            }

            @Override
            public void retried() {
            }
        }, List.of(), d -> { });
    }

    @AfterEach
    void stop() {
        customer.stop(0);
    }

    private JsonNode sent(String topic) {
        String event = """
                {"specversion":"1.0","id":"e1","type":"payments.alert.raised.v1","tenantid":"bank-a","data":{"alertId":"alt_9",
                 "partyId":"C-1001","kind":"PAYMENT_RETURNED","topic":"%s","title":"The title","body":"S$500.00 to Tan W*** M*** on 1 Mar 2027",
                 "amount":{"currency":"SGD","amountMinor":50000},"counterpartyNameMasked":"Tan W*** M***"}}""".formatted(topic);
        assertThat(notifier.handleMessage(event)).isEqualTo(AlertNotifier.Result.SENT);
        assertThat(bodies).hasSize(1);
        return JSON.readTree(bodies.get(0));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            PLAN_PAYMENT_MISSED | We did not make a repeating payment. Nothing was sent. Open Alerts in the app to see which one.
            LIMIT_RAISED | Your higher limit has started. If you did not ask for this, open the app and contact us.
            MONEY_LOCK_RELEASED | Your locked money is available again. If you did not ask for this, open the app and contact us.""")
    void theMessageIsGeneralAndCarriesNoAmountAndNoName(String topic, String text) {
        JsonNode body = sent(topic);
        assertThat(body.path("message").asString()).isEqualTo(text);
        assertThat(body.path("template").asString()).isEqualTo(topic);
        assertThat(body.path("reference").asString()).isEqualTo("alt_9");
        assertThat(body.hasNonNull("amount")).isFalse();
        assertThat(body.hasNonNull("payeeNameMasked")).isFalse();
        assertThat(bodies.get(0)).doesNotContain("500").doesNotContain("50000").doesNotContain("Tan").doesNotContain("Mar");
    }

    @Test
    void noGeneralTextNamesAnAmount() {
        assertThat(props.kinds().values()).extracting(AlertNotifyProperties.Route::text).filteredOn(java.util.Objects::nonNull)
                .hasSizeGreaterThanOrEqualTo(3).allSatisfy(t -> assertThat(t).doesNotContainPattern("[0-9$*{]"));
    }
}
