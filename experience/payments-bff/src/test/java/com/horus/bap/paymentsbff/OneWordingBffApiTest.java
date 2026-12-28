package com.horus.bap.paymentsbff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * One wording for payments not sent, and one for payments in progress (#661). Payments is a local server, so the real gateways run and
 * the whole answer of each route is compared: status code, headers and body. The bank's own lines for the two states are set here, to
 * show that a configured line cannot bring a second wording back.
 */
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false",
    "payments-bff.wording.states.BLOCKED.headline=Set by the bank", "payments-bff.wording.states.BLOCKED.detail=Not for the customer.",
    "payments-bff.wording.states.PENDING_REVIEW.headline=Set by the bank", "payments-bff.wording.states.PENDING_REVIEW.detail=Not for the customer."})
@AutoConfigureMockMvc
class OneWordingBffApiTest {

    static final String PMT = "pmt_01JZ9K3Q7M8T3V5R4N6P2B1CFA";
    static final AtomicReference<String> STATE = new AtomicReference<>();
    static final HttpServer PAYMENTS = payments();

    @Autowired MockMvc mvc;
    @MockitoBean PaymentProcess process;
    @MockitoBean SessionStore store;
    @MockitoBean JwtDecoder decoder;

    @DynamicPropertySource
    static void paymentsUrl(DynamicPropertyRegistry r) {
        r.add("payments-bff.process.payments-url", () -> "http://localhost:" + PAYMENTS.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        PAYMENTS.stop(0);
    }

    /** Payments with one order, in the state the test sets. */
    private static HttpServer payments() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext("/", ex -> {
                String order = "{\"paymentId\":\"" + PMT + "\",\"paymentType\":\"SG_FAST_ACCOUNT\",\"status\":\"" + STATE.get()
                        + "\",\"payeeName\":\"T*** W***\",\"reference\":\"Rent\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12050},"
                        + "\"createdAt\":\"2026-12-24T02:00:00Z\",\"pending\":false}";
                String path = ex.getRequestURI().getPath();
                String body = path.endsWith("/entry") ? "{\"entry\":{\"entryId\":\"E1\",\"payment\":" + order + "}}"
                        : path.endsWith("/activity") ? "{\"data\":[{\"entryId\":\"E1\",\"payment\":" + order + "}],\"inProgress\":[" + order + "],\"notSent\":[{\"at\":\"2026-12-24T02:00:00Z\",\"payment\":" + order + "}],\"hasNext\":false}"
                        : path.endsWith("/receipt") ? "{\"payment\":" + order + ",\"fromAccountId\":\"100-200001-1\",\"recallOptions\":{\"allowed\":false,\"reasonCode\":\"RECALL_NOT_ALLOWED\"}}"
                        : path.endsWith("/tracking") ? "{\"paymentId\":\"" + PMT + "\",\"status\":\"" + STATE.get() + "\",\"steps\":[],\"late\":false}"
                        : "{\"data\":[" + order + "],\"hasNext\":false}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, bytes.length);
                ex.getResponseBody().write(bytes);
                ex.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private String answer(MockHttpServletRequestBuilder request) throws Exception {
        MockHttpServletResponse r = mvc.perform(request.with(StepUpBffApiTest.satish()).header("X-Correlation-Id", "corr-661")).andReturn().getResponse();
        StringBuilder all = new StringBuilder().append(r.getStatus()).append('\n');
        r.getHeaderNames().stream().sorted().forEach(h -> all.append(h).append(": ").append(r.getHeaders(h)).append('\n'));
        return all.append(r.getContentAsString()).toString();
    }

    private String answerIn(String state, String route) throws Exception {
        STATE.set(state);
        String[] r = route.split(" ");
        return answer(get(r[0]).accept(r.length > 1 ? MediaType.parseMediaType(r[1]) : MediaType.APPLICATION_JSON));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/payments/accounts/100-200001-1/activity", "/v1/payments/accounts/100-200001-1/activity/entry?reference=E1",
        "/v1/payments/" + PMT + "/receipt", "/v1/payments/" + PMT + "/receipt text/plain", "/v1/payments/" + PMT + "/tracking", "/v1/payments/scheduled"})
    void everyRouteThatReadsAnOrderHasOneAnswerPerWording(String route) throws Exception {
        String refused = answerIn("REJECTED", route);
        assertThat(refused).startsWith("200\n").contains(route.endsWith("plain") ? "Not sent" : "\"status\":\"REJECTED\"");
        assertThat(answerIn("BLOCKED", route)).isEqualTo(refused);

        String inProgress = answerIn("VALIDATED", route);
        assertThat(inProgress).startsWith("200\n").contains(route.endsWith("plain") ? "Checking your payment" : "\"status\":\"VALIDATED\"");
        assertThat(answerIn("PENDING_REVIEW", route)).isEqualTo(inProgress);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PAYMENT_BLOCKED", "NOT_SCREENED", "CORE_UNAVAILABLE"})
    void aRefusedPaymentReadsTheSameWhateverTheInternalCode(String code) throws Exception {
        assertThat(readWith(code)).isEqualTo(readWith("HUB_REJECTED")).contains("\"reasonCode\":\"PAYMENT_DECLINED\"");
        assertThat(createRefusedWith(code)).isEqualTo(createRefusedWith("HUB_REJECTED")).startsWith("422\n").contains("\"code\":\"PAYMENT_DECLINED\"");
    }

    private String readWith(String code) throws Exception {
        when(process.find(any(), any(), eq(PMT))).thenReturn(Optional.of(new PaymentStatus(PMT, State.REJECTED, "SG_FAST_ACCOUNT", "100-200001-1", null,
                Money.ofMinor("SGD", 12050), "Rent", code, "internal text " + code, null, Instant.parse("2026-12-24T02:00:00Z"),
                Instant.parse("2026-12-24T02:00:03Z"))));
        return answer(get("/v1/payments/" + PMT));
    }

    private String createRefusedWith(String code) throws Exception {
        org.mockito.Mockito.reset(process);
        when(process.start(any(), any(), any(), any())).thenThrow(new Refused(422, code, "internal text " + code));
        return answer(post("/v1/payments").header("Idempotency-Key", "k-661").contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"OWN_TRANSFER\",\"fromAccountId\":\"100-200001-1\",\"toAccountId\":\"100-200002-2\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":12050}}"));
    }

    @Test
    void aStateTheCustomerMaySeeIsLeftAsItIs() throws Exception {
        assertThat(answerIn("SENT", "/v1/payments/" + PMT + "/receipt")).contains("\"status\":\"SENT\"", "On its way");
    }
}
