package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.StandingInstructions.LastDue;
import com.horus.bap.paymentprocess.domain.model.ScheduleSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerPort;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Consumer side of the two calls that make a later payment of a plan (#732). The stubs come from the contracts payments verifies in its own
 * build, so the order this service sends is the one payments takes: an order without the plan's date matches no stub.
 */
@SpringBootTest(classes = LaterPaymentContractTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@AutoConfigureStubRunner(ids = "com.horus.bap:payments:+:stubs", stubsMode = StubsMode.CLASSPATH)
class LaterPaymentContractTest {

    static final String PLAN = "sti_01JD0000000000000000000CP1";

    @Configuration
    static class Empty {
    }

    @StubRunnerPort("com.horus.bap:payments") int paymentsPort;

    @Test
    void theOrderOfALaterPaymentIsBuiltFromThePlanAndNamesTheDatePaymentsGave() {
        DownstreamProperties props = new DownstreamProperties("http://localhost:" + paymentsPort, "http://unused", "http://unused", null,
                "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
        ServiceTokenProvider tokens = new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC());

        var plan = new RestStandingInstructions(RestClient.builder(), props, tokens).find("bank-a", PLAN, "C-1001", 2).orElseThrow();
        assertThat(plan.runnable()).isTrue();
        assertThat(plan.amount()).isEqualTo(Money.ofMinor("SGD", 50_000));
        assertThat(plan.lastDue()).isEqualTo(new LastDue(2, LocalDate.parse("2026-07-01"), true));

        var to = plan.creditor();
        var order = new RestOrdersV2Gateway(RestClient.builder(), props, tokens).create("bank-a", "contract-plan-second",
                new NewOrder("pmt_01JD0000000000000000000CP2", plan.paymentType(), plan.partyId(), plan.debtorAccountId(), null,
                        (String) to.get("accountNumber"), (String) to.get("bankCode"), (String) to.get("name"), plan.amount(), plan.remittance(),
                        "E2EPLANSECOND", "7c9e6679-7425-40de-944b-e07fc1f90ae8", null, null, null, null, null,
                        new ScheduleSpec(plan.lastDue().executionDate(), null, null, null, null, null, plan.instructionId(),
                                plan.lastDue().occurrence())));
        assertThat(order.status()).isEqualTo("INITIATED");
    }
}
