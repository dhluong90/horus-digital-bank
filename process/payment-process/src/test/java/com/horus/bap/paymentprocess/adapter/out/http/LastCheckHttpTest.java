package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.ReviewProcessSteps;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.service.NameCheckValidity;
import com.horus.bap.paymentprocess.application.service.ReviewStepsService;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** What the last check before sending (#716) makes of the answers of payments and customer, over real HTTP. */
class LastCheckHttpTest {

    private volatile int status = 200;
    private volatile String reply;
    private HttpServer server;
    private DownstreamProperties props;
    private final ServiceTokenProvider tokens = new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC());

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", x -> {
            byte[] out = reply.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", status < 400 ? "application/json" : "application/problem+json");
            x.sendResponseHeaders(status, out.length);
            x.getResponseBody().write(out);
            x.close();
        });
        server.start();
        String base = "http://localhost:" + server.getAddress().getPort();
        props = new DownstreamProperties(base, base, "http://unused", null, "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private AdapterResult beforeSending() {
        PaymentsGateway noNameCheck = (PaymentsGateway) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {PaymentsGateway.class},
                (p, m, a) -> {
                    throw new AssertionError("unexpected call " + m.getName());
                });
        var steps = new ReviewStepsService(new RestOrdersV2Gateway(RestClient.builder(), props, tokens), (tenant, party, type) -> Optional.empty(),
                new NameCheckValidity(noNameCheck), Clock.systemUTC(), Duration.ofSeconds(5));
        return ReviewProcessSteps.beforeSending(steps, tenant -> Map.of()).execute(new AdapterCall("bank-a", "inst-1", "check-now", "pmt_1", "job-1",
                "att-1", "tok-1", 1, Instant.now().plusSeconds(60), Map.of("paymentId", "pmt_1", "customerId", "C-1001", "paymentType",
                        "SG_FAST", "limitReservationId", "lim_1", "limitChannel", "MOBILE", "asking", "true")));
    }

    /** payments answers 409 when the reservation ended. That is an answer, so the case goes to repair; the engine has nothing to try again. */
    @Test
    void aReservationThatEndedIsAnAnswerForRepairAndNotAFailedStep() {
        status = 409;
        reply = "{\"code\":\"PAYMENT_STATE_CONFLICT\",\"detail\":\"Limit reservation lim_1 is EXPIRED\"}";

        assertThat(beforeSending()).isInstanceOfSatisfying(AdapterResult.Completed.class, done -> assertThat(done.toString())
                .contains("stopped=true", "repair=true", "reasonCode=PAYMENT_STATE_CONFLICT"));
    }

    @Test
    void anyOtherRefusalStillFailsTheStep() {
        status = 409;
        reply = "{\"code\":\"SOMETHING_ELSE\"}";
        assertThat(beforeSending()).isInstanceOf(AdapterResult.Failed.class);
        status = 404;
        assertThat(beforeSending()).isInstanceOf(AdapterResult.Failed.class);
    }

    private static String customer(String field, String value) {
        var fields = new java.util.LinkedHashMap<String, String>(Map.of("partyId", "\"C-1001\"", "status", "\"ACTIVE\"", "kycState", "\"CURRENT\"",
                "segment", "\"RETAIL\"", "restricted", "false", "channel", "\"PWA\""));
        if (value == null) {
            fields.remove(field);
        } else {
            fields.put(field, value);
        }
        return fields.entrySet().stream().map(e -> "\"" + e.getKey() + "\":" + e.getValue()).collect(java.util.stream.Collectors.joining(",", "{", "}"));
    }

    /** Each case alone would otherwise be read as an eligible customer. */
    @Test
    void aCustomerRecordWithAMissingOrUnknownFieldIsNeverReadAsEligible() {
        var customers = new RestCustomerGateway(RestClient.builder(), props, tokens);
        reply = customer("restricted", "false");
        assertThat(customers.partyFacts("bank-a", "C-1001").orElseThrow().restricted()).isFalse();
        String[][] cases = {{"restricted", null}, {"restricted", "null"}, {"restricted", "\"maybe\""}, {"status", null}, {"status", "null"},
            {"status", "\"\""}, {"status", "\"FROZEN\""}, {"kycState", null}, {"kycState", "null"}, {"kycState", "\"\""}, {"kycState", "\"LATER\""}};
        org.assertj.core.api.SoftAssertions.assertSoftly(all -> {
            for (String[] c : cases) {
                reply = customer(c[0], c[1]);
                all.assertThatThrownBy(() -> customers.partyFacts("bank-a", "C-1001")).as(c[0] + " " + c[1])
                        .isInstanceOf(DownstreamUnavailableException.class);
            }
        });
        reply = "{}";
        assertThatThrownBy(() -> customers.partyFacts("bank-a", "C-1001")).isInstanceOf(DownstreamUnavailableException.class);
    }
}
