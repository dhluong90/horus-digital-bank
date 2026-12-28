package com.horus.bap.paymentsbff.adapter.out.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.contract.stubrunner.spring.AutoConfigureStubRunner;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerProperties.StubsMode;
import org.springframework.cloud.contract.stubrunner.spring.StubRunnerPort;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Consumer side of the edge payments-bff to payment-process (D-052). The real {@link RestPaymentProcess} talks to WireMock
 * stubs generated from the contracts payment-process verifies in its own build; no hand-written mock of the service is used.
 */
@SpringBootTest(classes = PaymentProcessContractTest.Empty.class, webEnvironment = SpringBootTest.WebEnvironment.NONE)
@AutoConfigureStubRunner(ids = "com.horus.bap:payment-process:+:stubs", stubsMode = StubsMode.CLASSPATH)
class PaymentProcessContractTest {

    static final String EVERYDAY = "100-200001-1";
    static final String SAVINGS = "100-200002-9";

    @Configuration
    static class Empty {
    }

    @StubRunnerPort("com.horus.bap:payment-process") int port;

    private RestPaymentProcess adapter() {
        var http = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1).build();
        var factory = new org.springframework.http.client.JdkClientHttpRequestFactory(http);
        return new RestPaymentProcess(RestClient.builder().baseUrl("http://localhost:" + port).requestFactory(factory).build(),
                JsonMapper.builder().build(),
                new com.horus.bap.commons.web.ServiceTokenProvider(null, "payments-bff-svc", null, RestClient.builder(), java.time.Clock.systemUTC()),
                new com.horus.bap.paymentsbff.application.port.out.TokenExchange() {
                    @Override
                    public String exchange(String customerToken) {
                        return "exchanged-token-for-" + customerToken;
                    }

                    @Override
                    public String exchange(String customerToken, String scope) {
                        return "exchanged-token-for-" + customerToken + "-" + scope.replace(' ', '+');
                    }
                }, 2, java.util.Map.of("customer-pwa", "WEB"), "svc:payment.duplicate-answer tenant");
    }

    @org.junit.jupiter.api.BeforeEach
    void satishIsSignedIn() {
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("satish-access-token").header("alg", "none").claim("sub", "u-satish").claim("azp", "customer-pwa").build();
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt));
    }

    @org.junit.jupiter.api.AfterEach
    void signOut() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void startingATransferIsAcceptedAndPending() {
        var started = adapter().start("bank-a", "C-1001", "contract-start-200",
                new Start("OWN_TRANSFER", EVERYDAY, SAVINGS, null, Money.ofMinor("SGD", 20000), "Top up savings", null));
        assertThat(started.paymentId()).startsWith("pmt_");
        assertThat(started.status()).isEqualTo(State.PENDING);
        assertThat(started.replay()).isFalse();
    }

    @Test
    void aStartedRequestKeyReadsBackWithItsPayment() {
        var r = adapter().readRequestKey("bank-a", "C-1001", "k-contract-started");
        assertThat(r.state()).isEqualTo(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyState.STARTED);
        assertThat(r.paymentId()).isEqualTo("pmt_01JD00000000000000000000C1");
    }

    @Test
    void aRunningRequestKeyReadsBackInProgressAndAnUnusedOneAsNone() {
        var running = adapter().readRequestKey("bank-a", "C-1001", "k-contract-running");
        assertThat(running.state()).isEqualTo(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyState.IN_PROGRESS);
        assertThat(running.paymentId()).isNull();
        var none = adapter().readRequestKey("bank-a", "C-1001", "k-contract-never");
        assertThat(none.state()).isEqualTo(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyState.NONE);
    }

    @Test
    void aFinishedTransferReadsBackAsCompleted() {
        var s = adapter().find("bank-a", "C-1001", "pmt_01JD00000000000000000000C1").orElseThrow();
        assertThat(s.status()).isEqualTo(State.COMPLETED);
        assertThat(s.amount()).isEqualTo(Money.ofMinor("SGD", 20000));
        assertThat(s.fromAccountId()).isEqualTo(EVERYDAY);
        assertThat(s.reference()).isEqualTo("Top up savings");
        assertThat(s.completedAt()).isNotNull();
    }

    @Test
    void aPaymentWaitingForTheCustomersStepUpReadsBackAsPendingAuth() {
        var s = adapter().find("bank-a", "C-1001", "pmt_01JD00000000000000000000C3").orElseThrow();
        assertThat(s.status()).isEqualTo(State.PENDING_AUTH);
        assertThat(s.terminal()).isFalse();
        assertThat(s.amount()).isEqualTo(Money.ofMinor("SGD", 100000));
    }

    @Test
    void aTransferOverTheDailyLimitReadsBackAsRejectedWithTheLimitReason() {
        var s = adapter().find("bank-a", "C-1001", "pmt_01JD00000000000000000000C2").orElseThrow();
        assertThat(s.status()).isEqualTo(State.REJECTED);
        assertThat(s.reasonCode()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(s.amount()).isEqualTo(Money.ofMinor("SGD", 350000));
        assertThat(s.limit().daily()).isEqualTo(Money.ofMinor("SGD", 300000));
        assertThat(s.limit().usedToday()).isEqualTo(Money.ofMinor("SGD", 120000));
        assertThat(s.limit().remaining()).isEqualTo(Money.ofMinor("SGD", 180000));
        assertThat(s.limit().sendable()).isEqualTo(Money.ofMinor("SGD", 180000));
        assertThat(s.limit().resetsAt()).isEqualTo(java.time.Instant.parse("2026-11-26T16:00:00Z"));
    }

    @Test
    void anUnknownPaymentIsNotFound() {
        assertThat(adapter().find("bank-a", "C-1001", "pmt_01JD00000000000000000000X9")).isEmpty();
    }

    @Test
    void theStepUpTokenOfAPendingAuthPaymentIsDelivered() {
        adapter().sendStepUpToken("bank-a", "C-1001", "contract-step-up-ok", "pmt_01JD00000000000000000000C3",
                "sut_contractbffprocesscontractbffprocesscontract", "dev_satish");
    }

    @Test
    void aTokenForAPaymentThatIsNoLongerPendingAuthIsRefusedWithItsCode() {
        var e = org.junit.jupiter.api.Assertions.assertThrows(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused.class,
                () -> adapter().sendStepUpToken("bank-a", "C-1001", "contract-step-up-late", "pmt_01JD00000000000000000000C4",
                        "sut_contractbffprocesscontractbffprocesscontract", "dev_satish"));
        assertThat(e.status()).isEqualTo(409);
        assertThat(e.code()).isEqualTo("PAYMENT_NOT_PENDING");
    }

    @Test
    void aValueThatIsNotAStepUpTokenIsRefusedWithStepUpInvalid() {
        var e = org.junit.jupiter.api.Assertions.assertThrows(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused.class,
                () -> adapter().sendStepUpToken("bank-a", "C-1001", "contract-step-up-junk", "pmt_01JD00000000000000000000C3",
                        "not-a-step-up-token", "dev_satish"));
        assertThat(e.status()).isEqualTo(422);
        assertThat(e.code()).isEqualTo("STEP_UP_INVALID");
    }

    @Test
    void theStoredCreditorOfAPaymentToAnotherBankIsReadUnmaskedForTheBindingOnly() {
        var c = adapter().findCreditor("bank-a", "C-1001", "pmt_01JD00000000000000000000C5").orElseThrow();
        assertThat(com.horus.bap.paymentsbff.domain.model.CreditorRef.of(c.accountNumber(), c.bankCode())).isEqualTo("DBSSSGSG:0123456789");
        assertThat(c.toString()).doesNotContain("0123456789");
    }

    @Test
    void aPaymentThatIsNotTheCallersHasNoCreditor() {
        assertThat(adapter().findCreditor("bank-a", "C-1001", "pmt_01JD0000000000000000000099")).isEmpty();
    }

    @Test
    void aPaymentMadeFromAScannedQrReadsBackAsSgqr() {
        var s = adapter().find("bank-a", "C-1001", "pmt_01JD00000000000000000000C6").orElseThrow();
        assertThat(s.type()).isEqualTo("SGQR");
        assertThat(s.amount()).isEqualTo(Money.ofMinor("SGD", 1250));
    }

    @Test
    void aPaymentThatRepeatsAnEarlierOneShowsOnlyTheCustomersOwnEarlierPaymentMasked() {
        var s = adapter().find("bank-a", "C-1001", "pmt_01JD00000000000000000000C7").orElseThrow();
        assertThat(s.status()).isEqualTo(State.PENDING);
        assertThat(s.duplicateOf().payeeNameMasked()).isEqualTo("Ben L***");
        assertThat(s.duplicateOf().amount()).isEqualTo(Money.ofMinor("SGD", 20000));
        assertThat(s.duplicateOf().createdAt()).isEqualTo(java.time.Instant.parse("2026-12-14T09:56:00Z"));
    }

    @Test
    void satishAnswersTheRepeatWarningAndItIsDelivered() {
        adapter().answerDuplicate("bank-a", "C-1001", "contract-dup-answer", "pmt_01JD00000000000000000000C7", false);
    }

    @Test
    void anAnswerToAPaymentThatIsNotWaitingIsRefusedWithPaymentNotWaiting() {
        var e = org.junit.jupiter.api.Assertions.assertThrows(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused.class,
                () -> adapter().answerDuplicate("bank-a", "C-1001", "contract-dup-late", "pmt_01JD00000000000000000000C1", true));
        assertThat(e.status()).isEqualTo(409);
        assertThat(e.code()).isEqualTo("PAYMENT_NOT_WAITING");
    }

    @Test
    void anAnswerToAPaymentThatIsNotTheCustomersIsNotFound() {
        var e = org.junit.jupiter.api.Assertions.assertThrows(com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused.class,
                () -> adapter().answerDuplicate("bank-a", "C-1001", "contract-dup-other", "pmt_01JD00000000000000000000X9", true));
        assertThat(e.status()).isEqualTo(404);
        assertThat(e.code()).isEqualTo("PAYMENT_NOT_FOUND");
    }

    @Test
    void satishSeesOnlyHisOwnHeldPaymentWithTheTwoTimesAndNothingElse() {
        var held = adapter().listHeld("bank-a", "C-1001").held();
        assertThat(held).hasSize(1);
        var h = held.getFirst();
        assertThat(h.paymentId()).isEqualTo("pmt_01JD00000000000000000000C8");
        assertThat(h.amount()).isEqualTo(Money.ofMinor("SGD", 100000));
        assertThat(h.hold().callBackBy()).isEqualTo(java.time.Instant.parse("2026-12-15T23:42:00Z"));
        assertThat(h.hold().holdExpiresAt()).isEqualTo(java.time.Instant.parse("2026-12-16T12:42:00Z"));
    }
}
