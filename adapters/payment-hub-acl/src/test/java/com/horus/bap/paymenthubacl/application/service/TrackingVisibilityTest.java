package com.horus.bap.paymenthubacl.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.paymenthubacl.application.port.out.AnswerStore;
import com.horus.bap.paymenthubacl.application.port.out.HubEvents;
import com.horus.bap.paymenthubacl.application.port.out.MessageLog;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.domain.model.PollSchedule;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import com.horus.bap.paymenthubacl.domain.model.Submission;
import com.horus.bap.paymenthubacl.domain.model.SubmissionState;
import com.horus.bap.paymenthubacl.domain.model.TrackingStep;
import com.horus.bap.paymenthubacl.domain.model.TrackingUpdate;
import com.horus.bap.paymenthubacl.domain.model.TrackingVisibility;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A customer sees only the steps an allowlist names, as at most four steps; every other hub step is the neutral step, with no
 * agent, and the raw step stays in the message log (D-137).
 */
class TrackingVisibilityTest {

    private final MessageLog log = mock(MessageLog.class);
    private final HubEvents events = mock(HubEvents.class);
    private final PaymentHubService service = new PaymentHubService(mock(PaymentHubBackend.class), log, events, mock(AnswerStore.class),
            new TransactionTemplate(mock(PlatformTransactionManager.class)), Clock.systemUTC(), () -> "rcl_1",
            new PollSchedule(Duration.ofSeconds(2), Duration.ofMinutes(5), Duration.ofMinutes(10), 100), Duration.ofSeconds(60),
            TrackingVisibility.defaults());

    private static TrackingStep hubStep(String step, int sequence) {
        return new TrackingStep(step, "CITIUS33", "Citibank N.A.", sequence, Instant.now());
    }

    @Test
    void anyStepOutsideTheAllowlistIsTheNeutralStepWhateverItsNameOrCase() {
        TrackingVisibility v = TrackingVisibility.defaults();
        for (String name : List.of("ON_HOLD", "KYC_REVIEW", "HOLD", "FRAUD_CHECK", "compliance_hold", "AML_REVIEW_2", "", "x")) {
            TrackingStep shown = v.forCustomer(hubStep(name, 2));
            assertThat(shown.step()).as(name).isEqualTo("IN_PROGRESS");
            assertThat(shown.agentBic()).isNull();
            assertThat(shown.agentName()).isNull();
            assertThat(shown.sequence()).isEqualTo(2);
        }
    }

    @Test
    void aListedStepKeepsItsNameAndGetsItsPlaceOnTheFourStepLadderWhateverTheHubNumberedIt() {
        TrackingVisibility v = TrackingVisibility.defaults();
        assertThat(v.forCustomer(hubStep(" sent ", 7)).step()).isEqualTo("SENT");
        assertThat(v.forCustomer(hubStep("sent", 7)).sequence()).isEqualTo(1);
        assertThat(v.forCustomer(hubStep("AT_INTERMEDIARY", 9)).sequence()).isEqualTo(3);
        assertThat(v.forCustomer(hubStep("Credited", 12)).sequence()).isEqualTo(4);
        assertThat(v.forCustomer(hubStep("CREDITED", 12)).agentBic()).isEqualTo("CITIUS33");
    }

    @Test
    void aProfileOfMoreThanThreeVisibleStepsOrABadNameIsRefused() {
        assertThatThrownBy(() -> new TrackingVisibility(List.of("A", "B", "C", "D"), "IN_PROGRESS")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TrackingVisibility(List.of("sent step"), "IN_PROGRESS")).isInstanceOf(IllegalArgumentException.class);
        assertThat(new TrackingVisibility(List.of("RELEASED", "PAID"), "WORKING").forCustomer(hubStep("PAID", 1)).sequence()).isEqualTo(3);
    }

    @Test
    void anUnlistedStepBecomesAnEventWithTheNeutralStepAndTheRawStepIsOnlyInTheLog() {
        when(log.firstSeen(any(), any())).thenReturn(true);
        when(log.findByEndToEndId(any(), any())).thenReturn(Optional.of(new Submission("bank-a", "pmt_1", "E2E1", "uetr-1", ServiceLevel.SWIFT,
                Instant.now(), "h", SubmissionState.ACKNOWLEDGED, "HUB-1", null, null, "corr")));
        assertThat(service.receive("bank-a", new TrackingUpdate("m-1", "E2E1", "HUB-1", hubStep("SANCTIONS_HOLD", 2)))).isTrue();
        verify(log).append(eq("bank-a"), eq("pmt_1"), eq("uetr-1"), eq("TRACKED"), org.mockito.ArgumentMatchers.contains("SANCTIONS_HOLD"));
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> data = ArgumentCaptor.forClass(Map.class);
        verify(events).publish(eq("bank-a"), eq("payment-hub.payment.tracked.v1"), eq("pmt_1"), any(), eq("uetr-1"), data.capture());
        assertThat(data.getValue()).containsEntry("step", "IN_PROGRESS").containsEntry("sequence", 2).doesNotContainKey("agent");
        assertThat(data.getValue().toString()).doesNotContain("SANCTIONS");
    }
}
