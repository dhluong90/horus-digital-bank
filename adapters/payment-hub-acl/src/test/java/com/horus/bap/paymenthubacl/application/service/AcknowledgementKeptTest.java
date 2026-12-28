package com.horus.bap.paymenthubacl.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymenthubacl.application.port.out.AnswerStore;
import com.horus.bap.paymenthubacl.application.port.out.HubEvents;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.domain.model.HubCapabilities;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.PollSchedule;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A known acknowledgement is kept even when the answer to the key cannot be stored because another request took the key over. */
class AcknowledgementKeptTest {

    @Test
    void theAcknowledgementIsStoredFirstAndALostKeyLeavesItInPlace() {
        lostKey(new PaymentHubBackend.Acknowledged("HB-1215-0011-0042", HubStatus.ACCP, Instant.parse("2026-12-09T09:00:01Z")),
                202, SubmissionState.ACKNOWLEDGED, "HB-1215-0011-0042");
    }

    @Test
    void theHubsRefusalIsStoredFirstAndALostKeyLeavesItInPlace() {
        lostKey(new PaymentHubBackend.Rejected("AC04", "HB-1215-0011-0043"), 422, SubmissionState.REJECTED, "HB-1215-0011-0043");
    }

    @Test
    void aRefusedFxQuoteIsStoredFirstAndALostKeyLeavesItInPlace() {
        lostKey(new PaymentHubBackend.FxQuoteRefused("FX_QUOTE_EXPIRED"), 422, SubmissionState.REJECTED, null);
    }

    private void lostKey(PaymentHubBackend.SubmitOutcome outcome, int status, SubmissionState state, String hubReference) {
        PaymentHubBackend backend = mock(PaymentHubBackend.class);
        MessageLog log = mock(MessageLog.class);
        AnswerStore answers = mock(AnswerStore.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-09T09:00:00Z"), java.time.ZoneOffset.UTC);
        when(log.insert(any())).thenReturn(true);
        when(answers.claim(any(), any(), any(), any(), any())).thenReturn(Optional.empty());
        when(backend.capabilities(any())).thenReturn(new HubCapabilities(false, true, true, false));
        when(backend.submit(any(), any())).thenReturn(outcome);
        doThrow(new ProblemException(409, "IDEMPOTENCY_IN_FLIGHT", "Request in progress", "taken over"))
                .when(answers).complete(any(), eq(PaymentHubService.SUBMIT), any(), eq(status), any());
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        PaymentHubService service = new PaymentHubService(backend, log, mock(HubEvents.class), answers, new TransactionTemplate(tm), clock, () -> "rcl_1",
                new PollSchedule(Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofMinutes(10), 100), Duration.ofSeconds(60));
        // SGD 125.00 from Satish Kumar to Tan Mei Ling.
        PaymentInstruction order = new PaymentInstruction("pmt_01JD0000000000000000000001", "E2E01JD000000000000000000001",
                "7c9e6679-7425-40de-944b-e07fc1f90ae7", ServiceLevel.INSTANT, Money.ofMinor("SGD", 12500), null,
                Instant.parse("2026-12-09T10:00:00Z"), "100-200001-1", "Satish Kumar",
                new PaymentInstruction.Creditor("ACCOUNT", "200-100777-3", "DBSSSGSG", null, null, null, "Tan Mei Ling"),
                "Dinner", null, "HLD-0001");

        ProblemException lost = catchThrowableOfType(ProblemException.class, () -> service.submit("bank-a", order.paymentId(), order, "corr-1"));

        assertThat(lost.code()).isEqualTo("IDEMPOTENCY_IN_FLIGHT");
        // The acknowledgement is committed before the answer to the key is stored, so a lost key cannot roll it back.
        var inOrder = org.mockito.Mockito.inOrder(log, tm, answers);
        inOrder.verify(log).updateState(eq("bank-a"), eq(order.paymentId()), eq(state), hubReference == null ? isNull() : eq(hubReference), any());
        inOrder.verify(tm).commit(any());
        inOrder.verify(answers).complete(any(), eq(PaymentHubService.SUBMIT), any(), eq(status), any());
    }
}
