package com.horus.bap.ledger.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** An earmark on an account's available balance, mirrored from the core hold. PLACED moves to CAPTURED, RELEASED or EXPIRED, once. */
public record Hold(String tenantId, String holdId, String paymentId, String accountId, Money amount, HoldState status,
                   String coreHoldId, Instant createdAt, String holdKey, Instant expiresAt) {

    public Hold {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("a hold needs a positive amount");
        }
        expiresAt = expiresAt == null && createdAt != null ? createdAt.plusSeconds(86_400) : expiresAt;
    }

    public Hold(String tenantId, String holdId, String paymentId, String accountId, Money amount, HoldState status,
                String coreHoldId, Instant createdAt) {
        this(tenantId, holdId, paymentId, accountId, amount, status, coreHoldId, createdAt, null,
                createdAt == null ? null : createdAt.plusSeconds(86_400));
    }

    public boolean canTransition() {
        return status == HoldState.PLACED;
    }

    public boolean isExpiredAt(Instant now) {
        return status == HoldState.PLACED && expiresAt != null && !expiresAt.isAfter(now);
    }

    public Hold extendedTo(Instant newExpiresAt) {
        requirePlaced();
        if (newExpiresAt == null) {
            throw new IllegalArgumentException("expiresAt is required");
        }
        return new Hold(tenantId, holdId, paymentId, accountId, amount, status, coreHoldId, createdAt, holdKey, newExpiresAt);
    }

    public Hold captured() {
        requirePlaced();
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.CAPTURED, coreHoldId, createdAt, holdKey, expiresAt);
    }

    public Hold released() {
        requirePlaced();
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.RELEASED, coreHoldId, createdAt, holdKey, expiresAt);
    }

    public Hold expired() {
        requirePlaced();
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.EXPIRED, coreHoldId, createdAt, holdKey, expiresAt);
    }

    private void requirePlaced() {
        if (status != HoldState.PLACED) {
            throw new IllegalStateException("hold " + holdId + " is " + status);
        }
    }
}
