package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** Channel holds in the bank's core, through {@code core-acl} (pattern B, D-080). Called outside any transaction. */
public interface CoreHolds {

    sealed interface PlaceOutcome permits Placed, Insufficient {
    }

    record Placed(String holdId) implements PlaceOutcome {
    }

    record Insufficient(String reasonCode, String detail) implements PlaceOutcome {
    }

    /** Places the hold with Idempotency-Key and reference = paymentId, so a retry finds the same hold. */
    PlaceOutcome place(String tenantId, String paymentId, String accountId, Money amount, Instant expiresAt);

    /** Releases the hold; a hold already released, consumed or expired counts as done. */
    void release(String tenantId, String holdId, String paymentId);
}
