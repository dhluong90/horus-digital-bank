package com.horus.bap.paymentsbff.adapter.out.iam;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import java.time.Clock;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The iam adapter: the customer goes in the on-behalf headers, iam's problem codes pass through, and a 5xx is unavailable. */
class RestIamStepUpTest {

    private final RestClient.Builder builder = RestClient.builder().baseUrl("http://iam");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final RestIamStepUp iam = new RestIamStepUp(builder.build(), JsonMapper.builder().build(),
            new ServiceTokenProvider("", "payments-bff-svc", null, RestClient.builder(), Clock.systemUTC()));

    @Test
    void sendsTheCustomerInTheOnBehalfHeadersTheDisplayAndReadsTheChallenge() {
        server.expect(requestTo("http://iam/api/v1/step-ups"))
                .andExpect(header("X-Tenant-Id", "bank-a")).andExpect(header("X-Customer-Id", "C-1001")).andExpect(header("Idempotency-Key", "k-1"))
                .andExpect(jsonPath("$.display.payee").value("DBSSSGSG ****6789")).andExpect(jsonPath("$.display.amount").doesNotExist())
                .andRespond(withSuccess("{\"challengeId\":\"sup_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"action\":\"PAYEE_ADD\",\"method\":\"PASSKEY\","
                        + "\"status\":\"PENDING\",\"expiresAt\":\"2026-12-10T09:03:00Z\",\"attemptsRemaining\":5}", MediaType.APPLICATION_JSON));
        var issued = iam.challenge("bank-a", "C-1001", "k-1", "PAYEE_ADD", "PASSKEY", Map.of("payeeRef", "DBSSSGSG:0123456789"),
                new StepUpGateway.Display(null, null, "DBSSSGSG ****6789"));
        assertThat(issued.challenge().attemptsRemaining()).isEqualTo(5);
        assertThat(issued.replay()).isFalse();
    }

    @Test
    void passesIamsCodeThrough() {
        server.expect(requestTo("http://iam/api/v1/step-ups/sup_01JZ9K3Q7M8T3V5R4N6P2B1CFA/verify"))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                        .body("{\"status\":422,\"code\":\"STEP_UP_LOCKED\",\"detail\":\"Too many wrong attempts.\"}"));
        assertThatThrownBy(() -> iam.verify("bank-a", "C-1001", "k-2", "sup_01JZ9K3Q7M8T3V5R4N6P2B1CFA", "000000"))
                .isInstanceOfSatisfying(StepUpGateway.Refused.class, e -> {
                    assertThat(e.status()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("STEP_UP_LOCKED");
                    assertThat(e.getMessage()).doesNotContain("wrong attempts");
                });
    }

    @Test
    void aServerErrorOrARefusedServiceTokenIsUnavailable() {
        server.expect(requestTo("http://iam/api/v1/step-ups")).andRespond(withServerError());
        assertThatThrownBy(() -> iam.challenge("bank-a", "C-1001", "k-3", "PAYEE_ADD", null, Map.of("a", "1"), StepUpGateway.Display.NONE))
                .isInstanceOf(StepUpGateway.Unavailable.class);
        server.reset();
        server.expect(requestTo("http://iam/api/v1/step-ups")).andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> iam.challenge("bank-a", "C-1001", "k-4", "PAYEE_ADD", null, Map.of("a", "1"), StepUpGateway.Display.NONE))
                .isInstanceOf(StepUpGateway.Unavailable.class);
    }
}
