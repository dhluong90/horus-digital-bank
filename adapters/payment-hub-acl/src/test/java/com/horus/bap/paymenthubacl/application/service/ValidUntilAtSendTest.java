package com.horus.bap.paymenthubacl.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.application.port.in.PaymentHubUseCase.SubmitAnswer;
import com.horus.bap.paymenthubacl.application.port.out.AnswerStore;
import com.horus.bap.paymenthubacl.application.port.out.HubEvents;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.PollSchedule;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * D-083: the ACL forwards nothing after {@code validUntil}. The check runs again immediately before the hub call, so a
 * pool wait or a pause after the first check cannot forward the order late (review of #273, S1).
 */
class ValidUntilAtSendTest {

    static final Instant VALID_UNTIL = Instant.parse("2026-12-09T09:12:45Z");

    @Test
    void anOrderWhoseValidUntilPassesBeforeTheCallIsRefusedAndNeverSent() {
        PaymentHubBackend backend = mock(PaymentHubBackend.class);
        MessageLog log = mock(MessageLog.class);
        AnswerStore answers = mock(AnswerStore.class);
        Clock clock = mock(Clock.class);
        // First check 1 ms before validUntil; by the time the SUBMITTING row has committed, validUntil has passed.
        when(clock.instant()).thenReturn(VALID_UNTIL.minusMillis(1), VALID_UNTIL.plusMillis(1));
        when(log.insert(any())).thenReturn(true);
        PaymentHubService service = new PaymentHubService(backend, log, mock(HubEvents.class), answers,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), clock, () -> "rcl_1",
                new PollSchedule(Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofMinutes(10), 100), Duration.ofSeconds(60));

        // SGD 125.00 from Satish Kumar to Tan Mei Ling, the rule-card example.
        PaymentInstruction order = new PaymentInstruction("pmt_01JD0000000000000000000001", "E2E01JD000000000000000000001",
                "7c9e6679-7425-40de-944b-e07fc1f90ae7", ServiceLevel.INSTANT, Money.ofMinor("SGD", 12500), null, VALID_UNTIL,
                "100-200001-1", "Satish Kumar",
                new PaymentInstruction.Creditor("ACCOUNT", "200-100777-3", "DBSSSGSG", null, null, null, "Tan Mei Ling"),
                "Dinner", null, "HLD-0001");

        SubmitAnswer answer = service.submit("bank-a", order.paymentId(), order, "corr-1");

        assertThat(answer.status()).isEqualTo(422);
        assertThat(answer.refusal().code()).isEqualTo("VALID_UNTIL_PASSED");
        verify(backend, never()).submit(any(), any());
        verify(log).updateState(eq("bank-a"), eq(order.paymentId()), eq(SubmissionState.REFUSED_VALID_UNTIL), isNull(), isNull());
        verify(answers).complete(eq("bank-a"), eq(PaymentHubService.SUBMIT), eq(order.paymentId()), eq(422), any());
    }
}
