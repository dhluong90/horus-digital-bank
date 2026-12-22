package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerPort;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * Consumer side of payment-process to payments for {@code recordRuleDecision} (#329). The real {@link RestRuleDecisionSink} talks to stubs
 * generated from the contracts payments verifies in its own build: Satish's S$250.00 screening decision is accepted with its rule set version
 * and the decision key as the idempotency key; a decision for an unknown order is a 404 the process treats as "try again later".
 */
@SpringBootTest(classes = RuleDecisionSinkContractTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@AutoConfigureStubRunner(ids = "com.horus.bap:payments:+:stubs", stubsMode = StubsMode.CLASSPATH)
class RuleDecisionSinkContractTest {

    @Configuration
    static class Empty {
    }

    @StubRunnerPort("com.horus.bap:payments") int paymentsPort;

    private RestRuleDecisionSink sink() {
        DownstreamProperties props = new DownstreamProperties("http://localhost:" + paymentsPort, "http://unused", "http://unused", null,
                "services", null, Duration.ofSeconds(2), Duration.ofSeconds(5));
        return new RestRuleDecisionSink(RestClient.builder(), props,
                new ServiceTokenProvider(null, "services", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void aScreeningDecisionIsRecordedWithItsRuleSetVersion() {
        RuleDecisionRecord d = new RuleDecisionRecord("bank-a", "pmt_01JD0000000000000000000CS1", "SCREENING:dec_contract_screening_1",
                "SCREENING", "pay-screening", 3, "SCR-CLEAR", "ALLOW", null, Instant.parse("2026-12-01T00:00:00Z"),
                Instant.parse("2026-12-11T09:00:00Z"));

        assertThatCode(() -> sink().post(d)).doesNotThrowAnyException();
    }

    @Test
    void aDecisionForAnOrderPaymentsDoesNotKnowIsRetriedLater() {
        RuleDecisionRecord d = new RuleDecisionRecord("bank-a", "pmt_01JD00000000000000000000MISS", "LIMITS:dec_contract_missing_1", "LIMITS",
                "pay-limits", 2, null, "WITHIN_LIMIT", null, null, Instant.parse("2026-12-11T09:00:00Z"));

        assertThatThrownBy(() -> sink().post(d)).isInstanceOf(DownstreamUnavailableException.class);
    }
}
