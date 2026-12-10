package com.horus.bap.payments.adapter.out.iam;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Consumed;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Outcome;
import com.horus.bap.payments.application.port.out.CustomerStepUp.Refused;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerPort;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumer side of the edge payments to iam {@code consumeStepUp} (#381, D-052). The real {@link RestCustomerStepUp} talks to
 * the WireMock stubs generated from the contracts iam verifies in its own build ({@code contracts/payments/}).
 */
@SpringBootTest(classes = CustomerStepUpContractTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@AutoConfigureStubRunner(ids = "com.horus.bap:iam:+:stubs", stubsMode = StubsMode.CLASSPATH)
class CustomerStepUpContractTest {

    static final String TOKEN = "sut_paymentssignpaymentssignpaymentssignpayment";
    static final String EXPIRED = "sut_paymentsexpiredpaymentsexpiredpaymentsexpir";

    @Configuration
    static class Empty {
    }

    @StubRunnerPort("com.horus.bap:iam") int port;

    private Outcome consume(String key, String token, String paymentId, String amountMinor) {
        var adapter = new RestCustomerStepUp(RestClient.builder(), "http://localhost:" + port, Duration.ofSeconds(2),
                Duration.ofSeconds(3), new ServiceTokenProvider(null, "payments-svc", null, RestClient.builder(), Clock.systemUTC()),
                JsonMapper.builder().build());
        return adapter.consume("bank-a", "C-1001", key, token, "PAYMENT_ORDER_SIGN", Map.of("paymentId", paymentId,
                "debtorAccountId", "100-200001-1", "creditorRef", "100-300001-1", "currency", "SGD", "amountMinor", amountMinor));
    }

    @Test
    void satishsStepUpForSgd1000SignsTheOrderItWasIssuedFor() {
        assertThat(consume("contract-sign-ok", TOKEN, "pmt_01JD00000000000000000000S1", "100000"))
                .isInstanceOfSatisfying(Consumed.class, c -> {
                    assertThat(c.authorisationRef()).isEqualTo("sup_01JZ00000000000000000000S2");
                    assertThat(c.authMethod()).isEqualTo("PASSKEY");
                    assertThat(c.verifiedAt()).isNotNull();
                });
    }

    @Test
    void theSameStepUpForSgd10000IsRefused() {
        assertThat(consume("contract-sign-other-amount", TOKEN, "pmt_01JD00000000000000000000S1", "1000000"))
                .isEqualTo(new Refused("STEP_UP_INVALID"));
    }

    @Test
    void theSameStepUpReplayedForAnotherOrderIsRefused() {
        assertThat(consume("contract-sign-other-order", TOKEN, "pmt_01JD00000000000000000000S2", "100000"))
                .isEqualTo(new Refused("STEP_UP_INVALID"));
    }

    @Test
    void anExpiredTokenIsRefused() {
        assertThat(consume("contract-sign-expired", EXPIRED, "pmt_01JD00000000000000000000S3", "100000"))
                .isEqualTo(new Refused("STEP_UP_INVALID"));
    }
}
