package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.Objects;

/** The time a payment is held for a check: from the moment it was held, up to but not including the end (#674, D-146). */
public record HoldTime(Instant heldAt, Instant endsAt) {

    public HoldTime {
        Objects.requireNonNull(heldAt, "heldAt");
        Objects.requireNonNull(endsAt, "endsAt");
        if (!endsAt.isAfter(heldAt)) {
            throw new IllegalArgumentException("a hold ends after it begins");
        }
    }

    public boolean endedAt(Instant now) {
        return !now.isBefore(endsAt);
    }
}
