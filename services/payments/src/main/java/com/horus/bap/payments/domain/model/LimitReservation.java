package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/** Atomic reservation against a daily limit counter (W22, W55). */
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
    Instant releasedAt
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

    public boolean isExpiredAt(Instant now) {
        return status == ReservationStatus.RESERVED && !now.isBefore(expiresAt);
    }

    public LimitReservation release(Instant now) {
        if (status != ReservationStatus.RESERVED) {
            throw new IllegalStateException("Cannot release reservation in status " + status);
        }
        return new LimitReservation(
            tenantId, reservationId, reservationKey, paymentId, partyId, limitType,
            businessDate, amount, limit, ReservationStatus.RELEASED, expiresAt, createdAt, now
        );
    }

    public LimitReservation expire(Instant now) {
        if (status != ReservationStatus.RESERVED) {
            throw new IllegalStateException("Cannot expire reservation in status " + status);
        }
        return new LimitReservation(
            tenantId, reservationId, reservationKey, paymentId, partyId, limitType,
            businessDate, amount, limit, ReservationStatus.EXPIRED, expiresAt, createdAt, now
        );
    }
}
