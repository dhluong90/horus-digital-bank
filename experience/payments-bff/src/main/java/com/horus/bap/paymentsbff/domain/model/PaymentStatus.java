package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * What the channel shows about one payment. PENDING until the process ends; PENDING_AUTH while it waits for the customer to
 * confirm with step-up; COMPLETED means money moved.
 */
public record PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                            String reference, String reasonCode, String reasonMessage, LimitDetail limit, Instant createdAt,
                            Instant completedAt) {

    /** How the daily limit stood when a payment was declined: set only for REJECTED with LIMIT_EXCEEDED. */
    public record LimitDetail(Money daily, Money usedToday, Money remaining, Instant resetsAt) {
    }

    public enum State { PENDING, PENDING_AUTH, COMPLETED, REJECTED }

    public boolean terminal() {
        return status != State.PENDING && status != State.PENDING_AUTH;
    }
}
