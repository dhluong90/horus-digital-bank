package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/** Daily counter per party, limit type, business day, and currency (W22). */
public record LimitCounter(
    String tenantId,
    String partyId,
    String limitType,
    LocalDate businessDate,
    Money reserved,
    Instant updatedAt
) {

    public LimitCounter {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId is required");
        }
        if (limitType == null || limitType.isBlank()) {
            throw new IllegalArgumentException("limitType is required");
        }
        Objects.requireNonNull(businessDate, "businessDate");
        Objects.requireNonNull(reserved, "reserved");
        if (reserved.minorUnits() < 0) {
            throw new IllegalArgumentException("reserved minor units must not be negative");
        }
        Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public boolean canReserve(Money amount, Money limit) {
        if (!reserved.currency().equals(amount.currency()) || !reserved.currency().equals(limit.currency())) {
            throw new IllegalArgumentException("Currency mismatch across counter, amount, and limit");
        }
        return reserved.minorUnits() + amount.minorUnits() <= limit.minorUnits();
    }

    /** What is left of a daily limit, never below zero. */
    public Money left(Money daily) {
        return daily.compareTo(reserved) > 0 ? daily.minus(reserved) : Money.zero(daily.currency().getCurrencyCode());
    }

    public LimitCounter add(Money amount, Instant now) {
        return new LimitCounter(tenantId, partyId, limitType, businessDate, reserved.plus(amount), now);
    }

    public LimitCounter subtract(Money amount, Instant now) {
        long next = Math.max(0L, reserved.minorUnits() - amount.minorUnits());
        return new LimitCounter(tenantId, partyId, limitType, businessDate,
            Money.ofMinor(reserved.currency().getCurrencyCode(), next), now);
    }
}
