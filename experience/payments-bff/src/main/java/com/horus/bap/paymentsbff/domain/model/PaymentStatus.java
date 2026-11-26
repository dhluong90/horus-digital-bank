package com.horus.bap.paymentsbff.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** What the channel shows about one payment. PENDING until the process ends; COMPLETED means money moved. */
public record PaymentStatus(String paymentId, State status, String type, String fromAccountId, String toAccountId, Money amount,
                            String reference, String reasonCode, String reasonMessage, Instant createdAt, Instant completedAt) {

    public enum State { PENDING, COMPLETED, REJECTED }

    public boolean terminal() {
        return status != State.PENDING;
    }
}
