package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.adapter.out.process.EngineProcessLauncher;
import com.horus.bap.paymentprocess.domain.model.CaseStatus;
import com.horus.bap.paymentprocess.domain.model.LimitDecision;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import io.github.dhluong90.bpm.process.api.ProcessInstance;
import io.github.dhluong90.bpm.process.api.StartRequest;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PaymentCaseTest {

    @Test
    void opensWithInitialStageAndEmptyAttemptReservationAndResultMaps() {
        Instant now = Instant.parse("2026-11-28T10:00:00Z");
        PaymentCase opened = PaymentCase.open("bank-a", "pmt_1", "cust-1", "OWN_TRANSFER", "acc-1", "acc-2",
                Money.ofMinor("SGD", 10_000L), "lunch", "e2e-1", "uetr-1", now);

        assertThat(opened.stage()).isEqualTo("INITIATED");
        assertThat(opened.profileVersion()).isEqualTo(1);
        assertThat(opened.attempts()).isEmpty();
        assertThat(opened.reservations()).isEmpty();
        assertThat(opened.limit()).isEmpty();
        assertThat(opened.reserve()).isEmpty();
        assertThat(opened.screen()).isEmpty();
    }

    @Test
    void transitionsUpdateStageAttemptsReservationsAndResultMaps() {
        Instant now = Instant.parse("2026-11-28T10:00:00Z");
        PaymentCase c = PaymentCase.open("bank-a", "pmt_2", "cust-1", "OWN_TRANSFER", "acc-1", "acc-2",
                Money.ofMinor("SGD", 10_000L), "lunch", "e2e-2", "uetr-2", now);

        c = c.withStage("VALIDATION").bumpAttempt("pay-validation-v1");
        assertThat(c.stage()).isEqualTo("VALIDATION");
        assertThat(c.attempts()).containsEntry("pay-validation-v1", 1);

        c = c.withLimitDecision(new LimitDecision("pay-limits", 1, "ALLOW", "rule-ok", null));
        assertThat(c.stage()).isEqualTo("LIMITS");
        assertThat(c.attempts()).containsEntry("pay-limits", 1);
        assertThat(c.limit()).containsEntry("outcome", "ALLOW").containsEntry("ruleSet", "pay-limits");

        c = c.withStage("SCREENING")
                .bumpAttempt("pay-screening-v1")
                .withScreen(Map.of("outcome", "CLEAR", "caseId", "scr-1"));
        assertThat(c.stage()).isEqualTo("SCREENING");
        assertThat(c.attempts()).containsEntry("pay-screening-v1", 1);
        assertThat(c.screen()).containsEntry("outcome", "CLEAR").containsEntry("caseId", "scr-1");

        c = c.withStage("RESERVE")
                .bumpAttempt("pay-funds-reservation-v1")
                .withReservation("limitReservationId", "lr-1")
                .withReserve(Map.of("outcome", "RESERVED", "holdId", "hold-1"));
        assertThat(c.reservations()).containsEntry("limitReservationId", "lr-1");
        assertThat(c.reserve()).containsEntry("outcome", "RESERVED").containsEntry("holdId", "hold-1");

        PaymentCase completed = c.completed("hold-1", "jrnl-1", now.plusSeconds(5));
        assertThat(completed.status()).isEqualTo(CaseStatus.COMPLETED);
        assertThat(completed.stage()).isEqualTo("COMPLETED");
        assertThat(completed.reservations()).containsEntry("limitReservationId", "lr-1").containsEntry("holdId", "hold-1");
        assertThat(completed.reserve()).containsEntry("status", "CAPTURED").containsEntry("journalId", "jrnl-1");

        assertThatThrownBy(() -> completed.completed("hold-1", "jrnl-2", now.plusSeconds(6)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void launcherInitializesEmptyStageResultMapsAndCaseVariables() {
        AtomicReference<StartRequest> captured = new AtomicReference<>();
        ProcessEngine stub = (ProcessEngine) Proxy.newProxyInstance(
                ProcessEngine.class.getClassLoader(),
                new Class<?>[] {ProcessEngine.class},
                (proxy, method, args) -> {
                    if ("start".equals(method.getName())) {
                        StartRequest req = (StartRequest) args[0];
                        captured.set(req);
                        return new ProcessInstance("inst-1", "payment-order", 1, "pmt_3", "RUNNING",
                                req.variables(), List.of(), List.of(), 0L, "cust-1", Instant.now(), null);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });

        Instant now = Instant.parse("2026-11-28T10:00:00Z");
        PaymentCase opened = PaymentCase.open("bank-a", "pmt_3", "cust-1", "OWN_TRANSFER", "acc-1", "acc-2",
                Money.ofMinor("SGD", 5_000L), "note", "e2e-3", "uetr-3", now);
        String id = new EngineProcessLauncher(stub).start(opened, null, false);

        assertThat(id).isEqualTo("inst-1");
        Map<String, Object> vars = captured.get().variables();
        assertThat(vars).containsEntry("stage", "INITIATED")
                .containsEntry("profileVersion", 1)
                .containsEntry("attempts", Map.of())
                .containsEntry("reservations", Map.of())
                .containsEntry("limit", Map.of())
                .containsEntry("reserve", Map.of())
                .containsEntry("screen", Map.of());
    }
}
