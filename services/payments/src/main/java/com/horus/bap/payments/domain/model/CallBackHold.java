package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.List;

/**
 * A payment held for a bank call-back (#304, D-105). {@code callBackBy} is when the bank will call; {@code holdExpiresAt} is when the
 * payment is cancelled and the limit reservation released if the customer was not reached. The score and signals are for the operator
 * only and are never part of a customer-facing answer.
 */
public record CallBackHold(String tenantId, String paymentId, String partyId, String reservationId, Money amount, int score,
                           List<String> signals, Status status, Instant heldAt, Instant callBackBy, Instant holdExpiresAt,
                           Instant decidedAt, String decidedBy, String decisionReason) {

    public enum Status { HELD, RELEASED, CANCELLED, EXPIRED }

    public CallBackHold {
        signals = signals == null ? List.of() : List.copyOf(signals);
        if (!holdExpiresAt.isAfter(heldAt)) {
            throw new IllegalArgumentException("holdExpiresAt must be after the hold");
        }
        if (callBackBy.isAfter(holdExpiresAt)) {
            throw new IllegalArgumentException("callBackBy cannot be after holdExpiresAt");
        }
    }

    public boolean isHeld() {
        return status == Status.HELD;
    }

    public boolean isDueAt(Instant now) {
        return isHeld() && !now.isBefore(holdExpiresAt);
    }

    public CallBackHold decided(Status next, Instant at, String actor, String reason) {
        return new CallBackHold(tenantId, paymentId, partyId, reservationId, amount, score, signals, next, heldAt, callBackBy,
                holdExpiresAt, at, actor, reason);
    }
}
