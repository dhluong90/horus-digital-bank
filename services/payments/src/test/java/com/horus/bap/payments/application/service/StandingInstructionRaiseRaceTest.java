package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.StandingInstructionStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** D-122: a raise needs a step-up proof even when a parallel lowering made it a raise after the unlocked read. */
class StandingInstructionRaiseRaceTest {

    static final String T = "bank-a";
    static final Instant NOW = Instant.parse("2026-12-16T03:00:00Z");

    final StandingInstructionStore store = mock(StandingInstructionStore.class);
    final EventPublisher events = mock(EventPublisher.class);
    final Transactions tx = new Transactions() {
        @Override
        public <R> R inTransaction(java.util.function.Supplier<R> work) {
            return work.get();
        }
    };

    static StandingInstruction plan(long minor) {
        return new StandingInstruction(T, "si_1", "C-1001", "FAST", "ACC-1", Money.ofMinor("SGD", minor), Map.of(), null, null, null,
                null, StandingInstruction.Status.ACTIVE, 2, null, NOW, NOW);
    }

    @Test
    void lowerRacingRaiseWithoutProofIsRefusedAndNothingWritten() {
        // The unlocked read sees SGD 100.00, so SGD 80.00 looks like a lowering; a parallel lowering to SGD 50.00 commits first.
        when(store.find(T, "si_1")).thenReturn(Optional.of(plan(10_000)));
        when(store.findForUpdate(T, "si_1")).thenReturn(Optional.of(plan(5_000)));
        var service = new StandingInstructionService(store, mock(com.horus.bap.payments.application.port.in.FirstPayments.class), events, tx, mock(BusinessCalendar.class), Clock.fixed(NOW, ZoneOffset.UTC), ZoneOffset.UTC,
                3, Duration.ofDays(30), mock(BillReferenceProtector.class), mock(CustomerStepUp.class), "STANDING_INSTRUCTION_AMOUNT_RAISE", mock(PlanAlerts.class));

        assertThatThrownBy(() -> service.changeAmount(T, "si_1", "C-1001", Money.ofMinor("SGD", 8_000), null, "k1", "c1"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.status()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("STEP_UP_REQUIRED");
                });
        verify(store, never()).updateAmount(any(), anyString(), anyString(), any(), any());
    }
}
