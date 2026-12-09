package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * A channel hold as the core holds it (pattern B, D-080). {@code reference} is the payment id, how the caller finds the
 * hold after a timeout; {@code requestKey} is the Idempotency-Key it was placed with.
 */
public record Hold(String holdId, String accountId, Money amount, String reference, String requestKey, HoldStatus status,
                   Instant placedAt, Instant expiresAt, Instant releasedAt) {

    public Hold released(Instant at) {
        return new Hold(holdId, accountId, amount, reference, requestKey, HoldStatus.RELEASED, placedAt, expiresAt, at);
    }

    public Hold withStatus(HoldStatus next) {
        return new Hold(holdId, accountId, amount, reference, requestKey, next, placedAt, expiresAt, releasedAt);
    }

    /** True while the hold earmarks funds at {@code now}: active and not past its expiry. */
    public boolean earmarksAt(Instant now) {
        return status == HoldStatus.ACTIVE && (expiresAt == null || now.isBefore(expiresAt));
    }
}
