package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.SubprocessProcessSteps;
import com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters;
import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import com.horus.bap.paymentprocess.application.service.AlertNotifier;
import com.horus.bap.paymentprocess.application.service.NotifyService;
import com.horus.bap.paymentprocess.config.AlertNotifyProperties;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.web.client.RestClient;
import org.w3c.dom.Element;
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
    RestCustomerGateway gateway;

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
        gateway = new RestCustomerGateway(RestClient.builder(), new DownstreamProperties("http://unused",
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

    private JsonNode sent(String kind, String topic) {
        String event = """
                {"specversion":"1.0","id":"e1","type":"payments.alert.raised.v1","tenantid":"bank-a","data":{"alertId":"alt_9",
                 "partyId":"C-1001","kind":"%s",%s"title":"The title","body":"S$500.00 to Tan W*** M*** on 1 Mar 2027",
                 "amount":{"currency":"SGD","amountMinor":50000},"counterpartyNameMasked":"Tan W*** M***"}}""".formatted(kind, topic == null ? "" : "\"topic\":\"" + topic + "\",");
        assertThat(notifier.handleMessage(event)).isEqualTo(AlertNotifier.Result.SENT);
        assertThat(bodies).hasSize(1);
        return JSON.readTree(bodies.get(0));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', nullValues = "-", textBlock = """
            CREDIT_RECEIVED  | -                           | PAYMENT_RECEIVED            | You received money. Open Alerts in the app to see it.
            PAYMENT_RETURNED | -                           | PAYMENT_RETURNED            | A payment came back to your account. Open Alerts in the app to see it.
            RECALL_REQUESTED | -                           | PAYMENT_RECALL_REQUESTED    | We received a request to get a payment back. Open Activity in the app to see it. If this was not you, contact us.
            PAYMENT_RETURNED | RECALL_REFUSED              | PAYMENT_RECALL_REFUSED      | We could not get a payment back. Open Alerts in the app to see which one.
            REPAIR_RESOLVED  | -                           | PAYMENT_REPAIR_RESOLVED     | There is an update on your payment. Open Activity in the app to see it.
            PAYMENT_RETURNED | MANDATE_REQUESTED           | MANDATE_REQUESTED           | You have a new direct debit request. Open Direct debits in the app to check it. If you do not know who it is from, decline it.
            MANDATE_DEBIT    | -                           | MANDATE_DEBIT               | There is an update on a direct debit. Open Direct debits in the app to see it.
            MANDATE_ENDED    | -                           | MANDATE_ENDED               | A direct debit has ended. Open Direct debits in the app to see it.
            PAYMENT_RETURNED | LIMIT_RAISE_REQUESTED       | LIMIT_RAISE_REQUESTED       | A higher limit was requested. If this was not you, open Limits in the app to stop it, and contact us.
            PAYMENT_RETURNED | MONEY_LOCK_UNLOCK_REQUESTED | MONEY_LOCK_UNLOCK_REQUESTED | An unlock of your money was requested. If this was not you, open Money Lock in the app to stop it, and contact us.
            PAYMENT_RETURNED | PLAN_PAYMENT_MISSED         | PLAN_PAYMENT_MISSED         | We did not make a repeating payment. Nothing was sent. Open Alerts in the app to see which one.
            PAYMENT_RETURNED | LIMIT_RAISED                | LIMIT_RAISED                | Your higher limit has started. If you did not ask for this, open the app and contact us.
            PAYMENT_RETURNED | MONEY_LOCK_RELEASED         | MONEY_LOCK_RELEASED         | Your locked money is available again. If you did not ask for this, open the app and contact us.
            PAYMENT_RETURNED | PLAN_STOPPED                | PLAN_STOPPED                | A repeating payment was stopped. If this was not you, open Alerts in the app to see which one, and contact us.
            PAYMENT_RETURNED | PLAN_PAYMENT_SKIPPED        | PLAN_PAYMENT_SKIPPED        | A repeating payment was skipped. If this was not you, open Alerts in the app to see which one, and contact us.
            PAYMENT_RETURNED | SCHEDULED_PAYMENT_CANCELLED | SCHEDULED_PAYMENT_CANCELLED | A scheduled payment was cancelled. If this was not you, open Alerts in the app to see which one, and contact us.""")
    void theMessageIsGeneralAndCarriesNoAmountAndNoName(String kind, String topic, String template, String text) {
        JsonNode body = sent(kind, topic);
        assertThat(body.path("message").asString()).isEqualTo(text);
        assertThat(body.path("template").asString()).isEqualTo(template);
        assertThat(body.path("reference").asString()).isEqualTo("alt_9");
        assertThat(body.hasNonNull("amount")).isFalse();
        assertThat(body.hasNonNull("payeeNameMasked")).isFalse();
        assertThat(bodies.get(0)).doesNotContain("500").doesNotContain("Tan").doesNotContain("Mar");
    }

    @Test
    void everyKindThatIsSentHasATextWithoutAnAmount() {
        assertThat(props.kinds().values()).filteredOn(AlertNotifyProperties.Route::enabled).hasSize(16)
                .allSatisfy(r -> assertThat(r.text()).isNotBlank().doesNotContainPattern("[0-9$*{]"));
        assertThat(props.kinds().get("PLAN_PAYMENT_FAILED").enabled()).isFalse(); // the payment's own process has told it
        assertThat(props.kinds().get("PLAN_NOT_SET_UP").enabled()).isFalse(); // the same
    }

    /** The message about the result of a payment, also from an instance that started before the amount and the payee were taken out. */
    @Test
    void theMessageAboutTheResultOfAPaymentCarriesNoAmountAndNoName() {
        var step = SubprocessProcessSteps.sendAlert(new NotifyService(gateway, null));
        step.execute(new AdapterCall("bank-a", "inst-1", "send-alert", "pmt_1", "job-1", "att-1", "tok-1", 1, Instant.now(),
                Map.of("paymentId", "pmt_1", "occurrence", 1, "partyId", "C-1001", "channel", "PUSH", "event", "COMPLETED", "template", "PAYMENT_COMPLETED",
                        "message", "Your payment has been sent.", "currency", "SGD", "amountMinor", 50000L, "payeeNameMasked", "Tan W*** M***")));
        assertThat(bodies).hasSize(1);
        assertThat(JSON.readTree(bodies.get(0))).isEqualTo(JSON.readTree("""
                {"partyId":"C-1001","channel":"PUSH","event":"COMPLETED","template":"PAYMENT_COMPLETED","message":"Your payment has been sent.",
                 "reference":"pmt_1"}"""));
    }

    /** Every step of every process that sends a message, and every text of its rule set. */
    @Test
    void noProcessGivesAMessageAnAmountOrAName() throws Exception {
        int senders = 0;
        for (var file : new PathMatchingResourcePatternResolver().getResources("classpath:processes/*.bpmn")) {
            var doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file.getInputStream());
            var tasks = doc.getElementsByTagName("bpmn:serviceTask");
            for (int i = 0; i < tasks.getLength(); i++) {
                var task = (Element) tasks.item(i);
                if (!"customer.sendAlert".equals(task.getAttribute("horus:handler"))) {
                    continue;
                }
                senders++;
                List<String> names = new ArrayList<>();
                var inputs = task.getElementsByTagName("horus:input");
                for (int k = 0; k < inputs.getLength(); k++) {
                    names.add(((Element) inputs.item(k)).getAttribute("name"));
                }
                assertThat(names).as(file.getFilename())
                        .containsExactlyInAnyOrder("paymentId", "occurrence", "partyId", "channel", "event", "template", "message");
            }
        }
        assertThat(senders).isEqualTo(1);
        String rules = new ClassPathResource("rules/pay-notification.yaml").getContentAsString(StandardCharsets.UTF_8);
        assertThat(rules.lines().filter(l -> l.strip().startsWith("message:"))).hasSize(6)
                .allSatisfy(l -> assertThat(l).matches(" *message: \"'[A-Za-z ,.-]+'\""));
    }

    /** D-122: a bank may choose the channel and the words of these three, not whether they are sent. */
    @ParameterizedTest
    @ValueSource(strings = {"PLAN_STOPPED", "PLAN_PAYMENT_SKIPPED", "SCHEDULED_PAYMENT_CANCELLED"})
    void aStopASkipAndACancelCannotBeSwitchedOff(String kind) throws Exception {
        assertThatThrownBy(() -> withSetting(kind, "enabled", "false")).rootCause().hasMessage("alert-notify: " + kind + " cannot be switched off");
        assertThat(withSetting(kind, "channel", "SMS").kinds().get(kind)).satisfies(r -> {
            assertThat(r.enabled()).isTrue();
            assertThat(r.channel()).isEqualTo("SMS");
            assertThat(r.text()).isNotBlank();
        });
        assertThat(withSetting("CREDIT_RECEIVED", "enabled", "false").kinds().get("CREDIT_RECEIVED").enabled()).isFalse();
    }

    /** The settings of {@code application.yml} with one of them changed by the bank. */
    private static AlertNotifyProperties withSetting(String kind, String name, String value) throws Exception {
        var env = new StandardEnvironment();
        new YamlPropertySourceLoader().load("app", new ClassPathResource("application.yml")).forEach(env.getPropertySources()::addLast);
        env.getPropertySources().addFirst(new MapPropertySource("bank", Map.of("payment-process.alert-notify.kinds." + kind + "." + name, value)));
        return Binder.get(env).bind("payment-process.alert-notify", AlertNotifyProperties.class).get();
    }
}
