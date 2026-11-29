package com.horus.bap.ledger.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * An earmark on an account's available balance, mirrored from the core hold.
 * PAYMENT holds move from PLACED to CAPTURED, RELEASED or EXPIRED once.
 * FREEZE holds never auto-expire and move from PLACED to RELEASED only via reviewed release.
 */
public record Hold(String tenantId, String holdId, String paymentId, String accountId, Money amount, HoldState status,
                   HoldType holdType, String coreHoldId, Instant createdAt, String holdKey, Instant expiresAt,
                   String freezeReason, String reviewedBy, Instant reviewedAt) {

    public Hold {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("a hold needs a positive amount");
        }
        holdType = holdType == null ? HoldType.PAYMENT : holdType;
        if (holdType == HoldType.PAYMENT) {
            expiresAt = expiresAt == null && createdAt != null ? createdAt.plusSeconds(86_400) : expiresAt;
        }
    }

    public Hold(String tenantId, String holdId, String paymentId, String accountId, Money amount, HoldState status,
                String coreHoldId, Instant createdAt, String holdKey, Instant expiresAt) {
        this(tenantId, holdId, paymentId, accountId, amount, status, HoldType.PAYMENT, coreHoldId, createdAt,
                holdKey, expiresAt, null, null, null);
    }

    public Hold(String tenantId, String holdId, String paymentId, String accountId, Money amount, HoldState status,
                String coreHoldId, Instant createdAt) {
        this(tenantId, holdId, paymentId, accountId, amount, status, HoldType.PAYMENT, coreHoldId, createdAt, null,
                createdAt == null ? null : createdAt.plusSeconds(86_400), null, null, null);
    }

    public boolean isFreeze() {
        return holdType == HoldType.FREEZE;
    }

    public boolean canTransition() {
        return status == HoldState.PLACED;
    }

    public boolean isExpiredAt(Instant now) {
        return !isFreeze() && status == HoldState.PLACED && expiresAt != null && !expiresAt.isAfter(now);
    }

    public Hold extendedTo(Instant newExpiresAt) {
        requirePlaced();
        requirePaymentHold("extend");
        if (newExpiresAt == null) {
            throw new IllegalArgumentException("expiresAt is required");
        }
        return new Hold(tenantId, holdId, paymentId, accountId, amount, status, holdType, coreHoldId, createdAt,
                holdKey, newExpiresAt, freezeReason, reviewedBy, reviewedAt);
    }

    public Hold captured() {
        requirePlaced();
        requirePaymentHold("capture");
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.CAPTURED, holdType, coreHoldId,
                createdAt, holdKey, expiresAt, freezeReason, reviewedBy, reviewedAt);
    }

    public Hold released() {
        requirePlaced();
        requirePaymentHold("release");
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.RELEASED, holdType, coreHoldId,
                createdAt, holdKey, expiresAt, freezeReason, reviewedBy, reviewedAt);
    }

    public Hold reviewedReleased(String reviewer, Instant at) {
        requirePlaced();
        if (!isFreeze()) {
            throw new IllegalStateException("hold " + holdId + " is not a FREEZE hold");
        }
        if (reviewer == null || reviewer.isBlank()) {
            throw new IllegalArgumentException("reviewer is required");
        }
        if (at == null) {
            throw new IllegalArgumentException("reviewedAt is required");
        }
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.RELEASED, holdType, coreHoldId,
                createdAt, holdKey, expiresAt, freezeReason, reviewer, at);
    }

    public Hold expired() {
        requirePlaced();
        requirePaymentHold("expire");
        return new Hold(tenantId, holdId, paymentId, accountId, amount, HoldState.EXPIRED, holdType, coreHoldId,
                createdAt, holdKey, expiresAt, freezeReason, reviewedBy, reviewedAt);
    }

    private void requirePlaced() {
        if (status != HoldState.PLACED) {
            throw new IllegalStateException("hold " + holdId + " is " + status);
        }
    }

    private void requirePaymentHold(String operation) {
        if (isFreeze()) {
            throw new IllegalStateException("freeze hold " + holdId + " cannot " + operation + " without review");
        }
    }
}
