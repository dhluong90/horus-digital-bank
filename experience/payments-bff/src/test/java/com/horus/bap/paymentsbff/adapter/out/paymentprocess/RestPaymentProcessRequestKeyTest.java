package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyState;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The read of a request key below: STARTED must name its payment, and anything unclear is "not known yet", never NONE. */
class RestPaymentProcessRequestKeyTest {

    MockRestServiceServer server;
    RestPaymentProcess adapter;

    @BeforeEach
    void setUp() {
        var builder = RestClient.builder().baseUrl("http://process");
        server = MockRestServiceServer.bindTo(builder).build();
        adapter = new RestPaymentProcess(builder.build(), JsonMapper.builder().build(),
                new com.horus.bap.commons.web.ServiceTokenProvider(null, "payments-bff-svc", null, RestClient.builder(), java.time.Clock.systemUTC()),
                null, 2, Map.of("customer-pwa", "WEB"), "svc:payment.duplicate-answer tenant");
    }

    private void answer(String body) {
        server.expect(requestTo("http://process/process/v1/payments/requests/k-1")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    @Test
    void startedNamesItsPayment() {
        answer("{\"state\":\"STARTED\",\"paymentId\":\"pmt_1\"}");
        var r = adapter.readRequestKey("bank-a", "C-1001", "k-1");
        assertThat(r.state()).isEqualTo(RequestKeyState.STARTED);
        assertThat(r.paymentId()).isEqualTo("pmt_1");
    }

    @Test
    void startedWithoutAPaymentIdIsAnErrorNotNone() {
        answer("{\"state\":\"STARTED\"}");
        assertThatThrownBy(() -> adapter.readRequestKey("bank-a", "C-1001", "k-1")).isInstanceOf(Unavailable.class);
    }

    @Test
    void anUnknownStateIsAnError() {
        answer("{\"state\":\"SOMETHING\"}");
        assertThatThrownBy(() -> adapter.readRequestKey("bank-a", "C-1001", "k-1")).isInstanceOf(Unavailable.class);
    }
}
