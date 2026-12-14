package com.horus.bap.paymentprocess.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;

/**
 * When the bank will call a customer whose payment is held (D-105). The call-back time counts hours inside the call hours only: a hold
 * made outside them counts from the next opening, and a count that runs past closing carries over to the next day. The expiry is plain
 * clock time from the hold.
 *
 * @param opens  start of the call hours, local time
 * @param closes end of the call hours, local time; after {@code opens}
 * @param zone   the zone of the call hours
 */
public record CallBackSchedule(LocalTime opens, LocalTime closes, ZoneId zone) {

    public CallBackSchedule {
        if (!closes.isAfter(opens)) {
            throw new IllegalArgumentException("call hours must close after they open");
        }
    }

    /** The instant {@code hours} hours of call time after {@code heldAt}. */
    public Instant callBackBy(Instant heldAt, int hours) {
        ZonedDateTime cursor = heldAt.atZone(zone);
        if (cursor.toLocalTime().isBefore(opens)) {
            cursor = cursor.with(opens);
        } else if (!cursor.toLocalTime().isBefore(closes)) {
            cursor = cursor.plusDays(1).with(opens);
        }
        Duration remaining = Duration.ofHours(hours);
        while (true) {
            Duration available = Duration.between(cursor.toLocalTime(), closes);
            if (remaining.compareTo(available) <= 0) {
                return cursor.plus(remaining).toInstant();
            }
            remaining = remaining.minus(available);
            cursor = cursor.plusDays(1).with(opens);
        }
    }

    /** The instant the payment is cancelled when the customer has not been reached. */
    public static Instant holdExpiresAt(Instant heldAt, int hours) {
        return heldAt.plus(Duration.ofHours(hours));
    }
}
