package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.HoldResult;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Consumer side of the edge payment-process to ledger (D-052). The real {@link RestLedgerGateway} talks to WireMock stubs
 * generated from the contracts the ledger verifies in its own build; no hand-written mock of the ledger is involved.
 */
@SpringBootTest(classes = LedgerContractTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@AutoConfigureStubRunner(ids = "com.horus.bap:ledger:+:stubs", stubsMode = StubsMode.CLASSPATH)
class LedgerContractTest {

    static final String SATISH_EVERYDAY = "acc_01JD00000000000000000000A1";
    static final String SATISH_SAVINGS = "acc_01JD00000000000000000000A2";

    @Configuration
    static class Empty {
    }

    @StubRunnerPort("com.horus.bap:ledger") int ledgerPort;

    private RestLedgerGateway gateway() {
        DownstreamProperties props = new DownstreamProperties("http://unused", "http://localhost:" + ledgerPort,
                "http://unused", null, "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
        return new RestLedgerGateway(RestClient.builder(), props,
                new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void aHoldOfTwoHundredDollarsIsPlacedAndTheHoldIdIsRead() {
        HoldResult r = gateway().placeHold("bank-a", "contract-hold-200", "pmt_01JD00000000000000000000P1", SATISH_EVERYDAY, Money.ofMinor("SGD", 20000));
        assertThat(r).isInstanceOfSatisfying(HoldResult.Held.class, h -> assertThat(h.holdId()).startsWith("hld_"));
    }

    @Test
    void aHoldAboveTheBalanceIsRefusedWithInsufficientFunds() {
        HoldResult r = gateway().placeHold("bank-a", "contract-hold-too-much", "pmt_01JD00000000000000000000P2", SATISH_EVERYDAY,
                Money.ofMinor("SGD", 500001));
        assertThat(r).isInstanceOfSatisfying(HoldResult.Refused.class, f -> assertThat(f.reasonCode()).isEqualTo("INSUFFICIENT_FUNDS"));
    }

    @Test
    void aCoreThatIsDownIsReportedAsCoreUnavailable() {
        HoldResult r = gateway().placeHold("bank-a", "contract-hold-core-down", "pmt_01JD00000000000000000000P3", SATISH_EVERYDAY,
                Money.ofMinor("SGD", 30000));
        assertThat(r).isInstanceOfSatisfying(HoldResult.Refused.class, f -> assertThat(f.reasonCode()).isEqualTo("CORE_UNAVAILABLE"));
    }

    @Test
    void capturingTheHoldReturnsTheJournalId() {
        String journal = gateway().capture("bank-a", "contract-capture-1", "hld_01JD0000000000000000000H01", SATISH_SAVINGS);
        assertThat(journal).startsWith("jnl_");
    }
}
