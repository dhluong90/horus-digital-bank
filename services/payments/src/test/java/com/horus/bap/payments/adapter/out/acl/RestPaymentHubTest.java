package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.PaymentHub.HubDown;
import com.horus.bap.payments.application.port.out.PaymentHub.HubTimeout;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyMissing;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyThrottled;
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
                Money.ofMinor("SGD", 25_000), null, Instant.parse("2026-12-09T02:00:30Z"), "100-200001-1",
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

    // ---- proxy lookups (#292) ----------------------------------------------------------------------------------------

    ProxyAnswer lookupAnswering(HttpStatus status, String body, String retryAfter) {
        var response = status == HttpStatus.OK
                ? withSuccess(body, MediaType.APPLICATION_JSON)
                : withStatus(status).contentType(MediaType.APPLICATION_PROBLEM_JSON).body(body);
        if (retryAfter != null) {
            response = response.header("Retry-After", retryAfter);
        }
        server.expect(requestTo("http://payment-hub-acl/hub/v1/proxy-lookups"))
                .andExpect(content().json("{\"proxyType\":\"MOBILE\",\"proxyValue\":\"+6591234567\"}"))
                .andRespond(response);
        ProxyAnswer answer = hub.lookupProxy("bank-a", "MOBILE", "+6591234567");
        server.verify();
        server.reset();
        return answer;
    }

    @Test
    void tanWeiMingsMobileResolvesToTheHubsLookupAndMaskedName() {
        assertThat(lookupAnswering(HttpStatus.OK, """
                {"lookupId":"HUB-PXL-1","maskedName":"TAN W** M***","bankCode":"DBSSSGSG","expiresAt":"2026-12-09T02:10:00Z"}""", null))
                .isEqualTo(new ProxyFound("HUB-PXL-1", "TAN W** M***", "DBSSSGSG", Instant.parse("2026-12-09T02:10:00Z")));
    }

    @Test
    void unknownAndNotNameCheckableGiveTheSameAnswer() {
        assertThat(lookupAnswering(HttpStatus.NOT_FOUND, "{\"code\":\"PROXY_NOT_FOUND\"}", null)).isEqualTo(new ProxyMissing());
        assertThat(lookupAnswering(HttpStatus.UNPROCESSABLE_ENTITY, "{\"code\":\"PROXY_NOT_NAME_CHECKABLE\"}", null))
                .isEqualTo(new ProxyMissing());
    }

    @Test
    void theHubsOwnLimitCarriesItsRetryAfterAndIgnoresAnUnreadableOne() {
        assertThat(lookupAnswering(HttpStatus.TOO_MANY_REQUESTS, "{}", "30")).isEqualTo(new ProxyThrottled(30L));
        assertThat(lookupAnswering(HttpStatus.TOO_MANY_REQUESTS, "{}", "Wed, 09 Dec 2026 02:00:00 GMT"))
                .isEqualTo(new ProxyThrottled(null));
    }

    @Test
    void aHubThatAnswers504IsATimeoutAndOneThatAnswers503OrNothingIsUnavailable() {
        assertThatThrownBy(() -> lookupAnswering(HttpStatus.GATEWAY_TIMEOUT, "{\"code\":\"HUB_TIMEOUT\"}", null))
                .isExactlyInstanceOf(HubTimeout.class);
        server.reset();
        assertThatThrownBy(() -> lookupAnswering(HttpStatus.SERVICE_UNAVAILABLE, "{\"code\":\"HUB_UNAVAILABLE\"}", null))
                .isExactlyInstanceOf(HubDown.class);
    }

    @Test
    void aReadTimeoutIsATimeoutButARefusedOrTimedOutConnectIsUnavailable() {
        server.expect(requestTo("http://payment-hub-acl/hub/v1/proxy-lookups"))
                .andRespond(request -> { throw new java.net.SocketTimeoutException("Read timed out"); });
        assertThatThrownBy(() -> hub.lookupProxy("bank-a", "MOBILE", "+6591234567")).isExactlyInstanceOf(HubTimeout.class);
        server.reset();
        server.expect(requestTo("http://payment-hub-acl/hub/v1/proxy-lookups"))
                .andRespond(request -> { throw new java.net.SocketTimeoutException("Connect timed out"); });
        assertThatThrownBy(() -> hub.lookupProxy("bank-a", "MOBILE", "+6591234567")).isExactlyInstanceOf(HubDown.class);
        server.reset();
        server.expect(requestTo("http://payment-hub-acl/hub/v1/proxy-lookups"))
                .andRespond(request -> { throw new java.net.ConnectException("Connection refused"); });
        assertThatThrownBy(() -> hub.lookupProxy("bank-a", "MOBILE", "+6591234567")).isExactlyInstanceOf(HubDown.class);
    }
}
