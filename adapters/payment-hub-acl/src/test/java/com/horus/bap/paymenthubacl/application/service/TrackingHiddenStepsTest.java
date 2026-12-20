package com.horus.bap.paymenthubacl.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.horus.bap.paymenthubacl.application.port.out.AnswerStore;
import com.horus.bap.paymenthubacl.application.port.out.HubEvents;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.domain.model.PollSchedule;
import com.horus.bap.paymenthubacl.domain.model.TrackingStep;
import com.horus.bap.paymenthubacl.domain.model.TrackingUpdate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A customer is never told of a screening or compliance hold, and sees at most four tracking steps (D-137). */
class TrackingHiddenStepsTest {

    private final MessageLog log = mock(MessageLog.class);
    private final HubEvents events = mock(HubEvents.class);
    private final PaymentHubService service = new PaymentHubService(mock(PaymentHubBackend.class), log, events, mock(AnswerStore.class),
            new TransactionTemplate(mock(PlatformTransactionManager.class)), Clock.systemUTC(), () -> "rcl_1",
            new PollSchedule(Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofMinutes(10), 100), Duration.ofSeconds(60),
            Set.of("ON_HOLD", "SCREENING"));

    private static TrackingUpdate update(String step, int sequence) {
        return new TrackingUpdate("m-" + step + sequence, "E2E1", "HUB-1", new TrackingStep(step, null, null, sequence, Instant.now()));
    }

    @Test
    void aHoldStepIsDroppedBeforeTheInboxAndNoEventIsMade() {
        assertThat(service.receive("bank-a", update("ON_HOLD", 2))).isFalse();
        assertThat(service.receive("bank-a", update("SCREENING", 2))).isFalse();
        verify(log, never()).firstSeen(any(), any());
        verify(events, never()).publish(any(), any(), any(), any(), any(), any());
    }

    @Test
    void aFifthStepIsDropped() {
        assertThat(service.receive("bank-a", update("CREDITED", 5))).isFalse();
        verify(log, never()).firstSeen(any(), any());
    }
}
