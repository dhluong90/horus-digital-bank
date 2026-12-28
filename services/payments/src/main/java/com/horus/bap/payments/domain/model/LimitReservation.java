package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Atomic reservation against a daily limit counter (W22, W55). A reservation is pinned when its payment is handed to the
 * hub: from then on the expiry sweep leaves it alone, and only the order's outcome ends it (CONSUMED on settlement,
 * RELEASED on failure).
 */
public record LimitReservation(
    String tenantId,
    String reservationId,
    String reservationKey,
    String paymentId,
    String partyId,
    String limitType,
    LocalDate businessDate,
    Money amount,
    Money limit,
    ReservationStatus status,
    Instant expiresAt,
    Instant createdAt,
    Instant releasedAt,
    Instant pinnedAt
) {

    public LimitReservation {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (reservationId == null || reservationId.isBlank()) {
            throw new IllegalArgumentException("reservationId is required");
        }
        if (reservationKey == null || reservationKey.isBlank()) {
            throw new IllegalArgumentException("reservationKey is required");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId is required");
        }
        if (limitType == null || limitType.isBlank()) {
            throw new IllegalArgumentException("limitType is required");
        }
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(limit, "limit");
        if (amount.minorUnits() <= 0 || limit.minorUnits() <= 0) {
            throw new IllegalArgumentException("amount and limit must be positive");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    /** A pinned reservation never expires: its payment is in flight and only the outcome may end it. */
    public boolean isExpiredAt(Instant now) {
        return status == ReservationStatus.RESERVED && pinnedAt == null && !now.isBefore(expiresAt);
    }

    public boolean isPinned() {
        return pinnedAt != null;
    }

    /** Reserved for this payment of this party; a reservation that names no payment belongs to none. */
    public boolean belongsTo(String payment, String party) {
        return payment.equals(paymentId) && partyId.equals(party);
    }

    /** Names a payment, and not this one. */
    public boolean namesAnother(String payment) {
        return paymentId != null && !paymentId.equals(payment);
    }

    /** Still counted in the limit counter. */
    public boolean isCounted() {
        return status == ReservationStatus.RESERVED || status == ReservationStatus.CONSUMED;
    }

    public LimitReservation release(Instant now) {
        if (status != ReservationStatus.RESERVED) {
            throw new IllegalStateException("Cannot release reservation in status " + status);
        }
        return with(ReservationStatus.RELEASED, now, pinnedAt);
    }

    public LimitReservation expire(Instant now) {
        if (status != ReservationStatus.RESERVED || pinnedAt != null) {
            throw new IllegalStateException("Cannot expire reservation in status " + status + (pinnedAt != null ? " (pinned)" : ""));
        }
        return with(ReservationStatus.EXPIRED, now, null);
    }

    /** The payment is handed to the hub: the reservation stays counted until the order settles or fails. */
    public LimitReservation pin(Instant now) {
        if (status != ReservationStatus.RESERVED) {
            throw new IllegalStateException("Cannot pin reservation in status " + status);
        }
        return pinnedAt != null ? this : with(status, releasedAt, now);
    }

    /** The payment settled: the amount stays in the counter for the rest of the business day. */
    public LimitReservation consume(Instant now) {
        if (status == ReservationStatus.CONSUMED) {
            return this;
        }
        return with(ReservationStatus.CONSUMED, null, pinnedAt != null ? pinnedAt : now);
    }

    private LimitReservation with(ReservationStatus next, Instant closedAt, Instant pinned) {
        return new LimitReservation(
            tenantId, reservationId, reservationKey, paymentId, partyId, limitType,
            businessDate, amount, limit, next, expiresAt, createdAt, closedAt, pinned
        );
    }
}
