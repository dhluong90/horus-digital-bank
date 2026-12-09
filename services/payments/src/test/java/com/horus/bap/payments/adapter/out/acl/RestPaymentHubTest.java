package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.SubmitOutcome;
import com.horus.bap.payments.application.port.out.PaymentHub.Unavailable;
import com.horus.bap.payments.application.port.out.PaymentHub.Unconfirmed;
import java.time.Clock;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * A 503 means "nothing was sent" only when payment-hub-acl says so with HUB_UNAVAILABLE (Problem503). A 503 from a proxy or
 * an ingress in front of the ACL proves nothing, so the submission stays unconfirmed and is resolved by status query (D-082).
 */
class RestPaymentHubTest {

    static final String P1 = "pmt_01JD00000000000000000000H5";

    final RestClient.Builder builder = RestClient.builder().baseUrl("http://payment-hub-acl");
    final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    final RestPaymentHub hub = new RestPaymentHub(builder.build(),
            new ServiceTokenProvider("", "payments-svc", "", RestClient.builder(), Clock.systemUTC()), JsonMapper.builder().build());

    /** SGD 250.00 from Tan Wei Ming's savings account to his current account. */
    static Instruction ownTransfer() {
        return new Instruction(P1, "E2E01JD00000000000000000000H5", "7c9e6679-7425-40de-944b-e07fc1f90ae7", "INSTANT",
                Money.ofMinor("SGD", 25_000), null, Instant.parse("2026-12-09T02:00:30Z"), "acc_01JD00000000000000000000A1",
                "Tan Wei Ming", "ACCOUNT", "0123456789", null, null, null, "Savings to current", null);
    }

    SubmitOutcome submitAnswering503(String contentType, String body) {
        server.expect(requestTo("http://payment-hub-acl/hub/v1/payment-orders")).andExpect(header("Idempotency-Key", P1))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.parseMediaType(contentType)).body(body));
        SubmitOutcome outcome = hub.submit("bank-a", ownTransfer());
        server.verify();
        return outcome;
    }

    @Test
    void hubUnavailableFromTheAclMeansNothingWasSent() {
        SubmitOutcome outcome = submitAnswering503("application/problem+json", """
                {"type":"about:blank","title":"Hub unavailable","status":503,"code":"HUB_UNAVAILABLE",
                 "detail":"The hub is not reachable; nothing was sent."}""");

        assertThat(outcome).isInstanceOf(Unavailable.class);
    }

    @Test
    void a503FromAProxyIsUnconfirmed() {
        SubmitOutcome outcome = submitAnswering503("text/html", "<html><body>503 Service Temporarily Unavailable</body></html>");

        assertThat(outcome).isInstanceOf(Unconfirmed.class);
    }

    @Test
    void a503ProblemWithAnotherCodeIsUnconfirmed() {
        SubmitOutcome outcome = submitAnswering503("application/problem+json", """
                {"type":"about:blank","title":"Overloaded","status":503,"code":"UPSTREAM_OVERLOADED"}""");

        assertThat(outcome).isInstanceOf(Unconfirmed.class);
    }
}
