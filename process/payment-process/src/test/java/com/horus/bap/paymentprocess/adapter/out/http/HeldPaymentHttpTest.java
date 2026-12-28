package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

/** The calls to payments for a payment held for a check (#674), over real HTTP. */
class HeldPaymentHttpTest {

    record Answer(int status, String body) {
    }

    static final String BLOCK = "POST /api/v2/payment-orders/pmt_1:block";
    static final String TYPES = "GET /api/v2/payment-types";
    static final String CONTROLS = "POST /api/v1/payment-controls/C-1001:evaluate";
    static final String OPEN = "{\"data\":[{\"paymentType\":\"SG_P2P\",\"available\":true},{\"paymentType\":\"SG_BILL\",\"available\":false}]}";

    private final Map<String, Answer> answers = new HashMap<>();
    private final List<String> requests = new ArrayList<>();
    private String body;
    private String key;
    private HttpServer server;
    private RestOrdersV2Gateway orders;
    private RestPaymentStops stops;
    private RestPaymentsGateway payments;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", x -> {
            String request = x.getRequestMethod() + " " + x.getRequestURI().getPath();
            requests.add(request);
            body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            key = x.getRequestHeaders().getFirst("Idempotency-Key");
            Answer a = answers.getOrDefault(request, new Answer(404, "{\"code\":\"NOT_FOUND\"}"));
            byte[] out = a.body().getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", a.status() < 400 ? "application/json" : "application/problem+json");
            x.sendResponseHeaders(a.status(), out.length == 0 ? -1 : out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.start();
        DownstreamProperties props = new DownstreamProperties("http://localhost:" + server.getAddress().getPort(), "http://unused",
                "http://unused", null, "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
        ServiceTokenProvider tokens = new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC());
        orders = new RestOrdersV2Gateway(RestClient.builder(), props, tokens);
        stops = new RestPaymentStops(RestClient.builder(), props, tokens);
        payments = new RestPaymentsGateway(RestClient.builder(), props, tokens);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theOrderReadCarriesTheEndOfTheHold() {
        answers.put("GET /api/v2/payment-orders/pmt_1",
                new Answer(200, "{\"paymentId\":\"pmt_1\",\"status\":\"PENDING_REVIEW\",\"holdEndsAt\":\"2026-12-27T10:00:00Z\"}"));
        assertThat(orders.get("bank-a", "pmt_1").holdEndsAt()).isEqualTo(Instant.parse("2026-12-27T10:00:00Z"));
        answers.put("GET /api/v2/payment-orders/pmt_1", new Answer(200, "{\"paymentId\":\"pmt_1\",\"status\":\"VALIDATED\"}"));
        assertThat(orders.get("bank-a", "pmt_1").holdEndsAt()).isNull();
    }

    /** #701: an older payments, or a payment that keeps the end of its check, sends no {@code renewable}. */
    @Test
    void theNameCheckSaysWhetherItIsRenewedAndTheNameIsNotRead() {
        String lookup = "GET /api/v1/proxy-lookups/pxl_1";
        Instant end = Instant.parse("2026-12-28T10:00:00Z");
        for (Boolean renewable : new Boolean[] {null, true, false}) {
            answers.put(lookup, new Answer(200, "{\"lookupId\":\"pxl_1\",\"expiresAt\":\"" + end + "\""
                    + (renewable == null ? "" : ",\"renewable\":" + renewable) + "}"));
            assertThat(payments.nameCheck("bank-a", "pxl_1")).contains(new PaymentsGateway.NameCheck(end, renewable));
        }
        assertThat(payments.nameCheck("bank-a", "pxl_2")).isEmpty();
        assertThat(requests).containsOnly(lookup, "GET /api/v1/proxy-lookups/pxl_2");
    }

    /** Only the input of the current definition says that the instance waits. An older instance runs the same handler without it. */
    @Test
    void onlyAnInstanceThatWaitsSaysSoWhenItHoldsTheOrder() {
        answers.put("POST /api/v2/payment-orders/pmt_1:hold-for-review", new Answer(200, "{\"paymentId\":\"pmt_1\",\"status\":\"PENDING_REVIEW\"}"));
        OrderV2Steps steps = (OrderV2Steps) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {OrderV2Steps.class},
                (p, m, a) -> OrdersV2Gateway.class.getMethod(m.getName(), m.getParameterTypes()).invoke(orders, a));
        var hold = OrderV2ProcessSteps.holdForReview(steps);

        hold.execute(call(Map.of("paymentId", "pmt_1", "reviewCaseId", "rc-1", "waitsForDecision", "true")));
        assertThat(JsonMapper.builder().build().readValue(body, Map.class)).isEqualTo(Map.of("reviewCaseId", "rc-1", "waitsForDecision", true));
        hold.execute(call(Map.of("paymentId", "pmt_1", "reviewCaseId", "rc-1")));
        assertThat(JsonMapper.builder().build().readValue(body, Map.class)).isEqualTo(Map.of("reviewCaseId", "rc-1"));
    }

    private static AdapterCall call(Map<String, Object> inputs) {
        return new AdapterCall("bank-a", "inst-1", "hold-screening", "pmt_1", "job-1", "att-1", "tok-1", 1, Instant.now().plusSeconds(60), inputs);
    }

    @Test
    void anUndecidedHoldIsEndedOnlyIfThePaymentIsStillHeld() {
        answers.put(BLOCK, new Answer(200, "{\"paymentId\":\"pmt_1\",\"status\":\"BLOCKED\"}"));
        assertThat(orders.endUndecided("bank-a", "key-1", "pmt_1", "NOT_DECIDED_IN_TIME")).isInstanceOf(Done.class);
        assertThat(JsonMapper.builder().build().readValue(body, Map.class))
                .isEqualTo(Map.of("reasonCode", "NOT_DECIDED_IN_TIME", "onlyIfHeld", true));
        assertThat(key).isEqualTo("key-1");

        answers.put(BLOCK, new Answer(409, "{\"code\":\"PAYMENT_STATE_CONFLICT\",\"detail\":\"not held\"}"));
        assertThat(orders.endUndecided("bank-a", "key-1", "pmt_1", "NOT_DECIDED_IN_TIME")).isInstanceOf(Refused.class);
    }

    @Test
    void anOpenTypeAndNoStopOnTheCustomerLetThePaymentGoOn() {
        answers.put(TYPES, new Answer(200, OPEN));
        answers.put(CONTROLS, new Answer(204, ""));
        assertThat(stops.find("bank-a", "C-1001", "SG_P2P")).isEmpty();
        assertThat(requests).containsExactly(TYPES, CONTROLS);
        assertThat(body).isEqualTo("{\"paymentType\":\"SG_P2P\"}");
    }

    @Test
    void aTypeThatIsOffOrNotListedStopsThePayment() {
        answers.put(TYPES, new Answer(200, OPEN));
        assertThat(stops.find("bank-a", "C-1001", "SG_BILL")).contains("PAYMENT_TYPE_SUSPENDED");
        assertThat(stops.find("bank-a", "C-1001", "SG_OTHER")).contains("PAYMENT_TYPE_SUSPENDED");
    }

    @Test
    void aStopOnTheCustomerComesBackAsItsCodeOnly() {
        answers.put(TYPES, new Answer(200, OPEN));
        for (String code : List.of("DIGITAL_PAYMENTS_FROZEN", "PAYMENT_BLOCKED")) {
            answers.put(CONTROLS, new Answer(422, "{\"code\":\"" + code + "\",\"detail\":\"what an operator wrote\"}"));
            assertThat(stops.find("bank-a", "C-1001", "SG_P2P")).contains(code);
        }
    }

    /** An answer that says neither yes nor no never lets the payment go on. */
    @Test
    void anyOtherAnswerFailsTheStep() {
        answers.put(TYPES, new Answer(200, OPEN));
        answers.put(CONTROLS, new Answer(422, "{\"code\":\"SOMETHING_ELSE\"}"));
        assertThatThrownBy(() -> stops.find("bank-a", "C-1001", "SG_P2P")).isInstanceOf(RestClientResponseException.class);
        answers.put(CONTROLS, new Answer(503, "{\"code\":\"PAYMENT_CONTROLS_UNAVAILABLE\"}"));
        assertThatThrownBy(() -> stops.find("bank-a", "C-1001", "SG_P2P")).isInstanceOf(DownstreamUnavailableException.class);
        answers.put(TYPES, new Answer(200, "{}"));
        assertThatThrownBy(() -> stops.find("bank-a", "C-1001", "SG_P2P")).isInstanceOf(DownstreamUnavailableException.class);
    }
}
