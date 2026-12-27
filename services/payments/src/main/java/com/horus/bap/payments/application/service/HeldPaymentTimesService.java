package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.HeldPaymentTimes;
import com.horus.bap.payments.application.port.in.OrderHoldHooks;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.domain.model.HoldTime;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Fixes the end of each hold for a check when it begins and answers it afterwards (#674, D-146). A proposed decision that still waits lapses
 * when the payment leaves the hold (#676, D-149).
 */
public class HeldPaymentTimesService implements HeldPaymentTimes, OrderHoldHooks {

    private final HeldPaymentStore store;
    private final Duration holdTime;
    private final HeldPaymentSteps steps;

    public HeldPaymentTimesService(HeldPaymentStore store, Duration holdTime, HeldPaymentSteps steps) {
        this.steps = Objects.requireNonNull(steps);
        this.store = Objects.requireNonNull(store);
        this.holdTime = Objects.requireNonNull(holdTime);
    }

    @Override
    public void orderHeld(String tenantId, String paymentId, boolean waitsForDecision, String correlationId) {
        steps.lapseWaiting(tenantId, paymentId, correlationId); // left by a replica that did not know the decisions yet
        Instant now = store.now();
        store.saveHold(tenantId, paymentId, new HoldTime(now, now.plus(holdTime)), waitsForDecision);
    }

    @Override
    public void orderLeftHold(String tenantId, String paymentId, String correlationId) {
        // The row stays: it is what the hold was, and a later hold of the same payment replaces it.
        steps.lapseWaiting(tenantId, paymentId, correlationId);
    }

    @Override
    public HoldTime holdOf(String tenantId, String paymentId, Instant heldSince) {
        // A payment held before this release, or by a replica still on it, has no row: its last change was the hold.
        return store.findHold(tenantId, paymentId).orElseGet(() -> new HoldTime(heldSince, heldSince.plus(holdTime)));
    }

    @Override
    public boolean ended(String tenantId, String paymentId, Instant heldSince) {
        return holdOf(tenantId, paymentId, heldSince).endedAt(store.now());
    }
}
