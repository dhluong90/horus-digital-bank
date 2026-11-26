package com.horus.bap.ledger.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** An earmark on an account's available balance, mirrored from the core hold. PLACED moves to CAPTURED or RELEASED, once. */
public record Hold(String tenantId, String holdId, String paymentId, String accountId, Money amount, HoldState status,
                   String coreHoldId, Instant createdAt) {

    public Hold {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("a hold needs a positive amount");
        }
    }

    public boolean canTransition() {
        return status == HoldState.PLACED;
    }

    public Hold captured() {
        requirePlaced();
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.CAPTURED, coreHoldId, createdAt);
    }

    public Hold released() {
        requirePlaced();
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.RELEASED, coreHoldId, createdAt);
    }

    private void requirePlaced() {
        if (status != HoldState.PLACED) {
            throw new IllegalStateException("hold " + holdId + " is " + status);
        }
    }
}
