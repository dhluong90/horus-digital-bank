package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerPort;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Consumer side of the edge payment-process to payments for {@code signPaymentOrderV2} (#409, ADR-0010). The real
 * {@link RestOrdersV2Gateway} talks to WireMock stubs generated from the contracts payments verifies in its own build: a
 * verified token signs the order, a refused token is {@code 422 STEP_UP_INVALID} (data, the order stays PENDING_AUTH), and
 * {@code 503 STEP_UP_UNAVAILABLE} is an outage the engine retries with the same key.
 */
@SpringBootTest(classes = PaymentsSignContractTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@AutoConfigureStubRunner(ids = "com.horus.bap:payments:+:stubs", stubsMode = StubsMode.CLASSPATH)
class PaymentsSignContractTest {

    @Configuration
    static class Empty {
    }

    @StubRunnerPort("com.horus.bap:payments") int paymentsPort;

    private RestOrdersV2Gateway gateway() {
        DownstreamProperties props = new DownstreamProperties("http://localhost:" + paymentsPort, "http://unused", "http://unused", null,
                "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
        return new RestOrdersV2Gateway(RestClient.builder(), props,
                new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void aVerifiedTokenSignsTheOrderAndItReturnsToValidated() {
        var outcome = gateway().sign("bank-a", "contract-sign-ok", "pmt_01JD0000000000000000000CS1",
                "sut_contractsignokcontractsignokcontractsignok");

        assertThat(outcome).isInstanceOf(Done.class);
        assertThat(((Done) outcome).order().status()).isEqualTo("VALIDATED");
    }

    @Test
    void aTokenIamRefusesIsDataAndTheProcessKeepsWaiting() {
        var outcome = gateway().sign("bank-a", "contract-sign-refused", "pmt_01JD0000000000000000000CS2",
                "sut_contractsignrefusedcontractsignrefusedcont");

        assertThat(outcome).isInstanceOf(Refused.class);
        assertThat(((Refused) outcome).refusal().code()).isEqualTo("STEP_UP_INVALID");
    }

    @Test
    void whenIamCannotBeReachedTheSignIsAnOutageTheEngineRetries() {
        assertThatThrownBy(() -> gateway().sign("bank-a", "contract-sign-iam-down", "pmt_01JD0000000000000000000CS3",
                "sut_contractsigniamdowncontractsigniamdowncon")).isInstanceOf(DownstreamUnavailableException.class);
    }
}
