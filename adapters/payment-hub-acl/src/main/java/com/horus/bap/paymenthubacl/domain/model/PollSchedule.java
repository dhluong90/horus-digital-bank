package com.horus.bap.paymenthubacl.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * When the ACL next asks the hub about an open order (capability 1, review of #273 B1). An order of a poll-only hub is
 * asked after {@code interval}, then after twice as long each time nothing new is learned, up to {@code maxInterval}, so
 * a stuck order cannot keep newer orders out of a round. An order of a hub that pushes statuses is asked only every
 * {@code pushRecheck}, as a safety net for a lost push. A new status starts the backoff again.
 *
 * @param interval    the first wait after the order is opened, and the base of the backoff
 * @param maxInterval the longest wait between two polls of one order
 * @param pushRecheck the wait between two polls of one order when its hub pushes statuses
 * @param batch       orders polled per round, shared fairly across tenants
 */
public record PollSchedule(Duration interval, Duration maxInterval, Duration pushRecheck, int batch) {

    public PollSchedule {
        Objects.requireNonNull(interval, "interval");
        Objects.requireNonNull(maxInterval, "maxInterval");
        Objects.requireNonNull(pushRecheck, "pushRecheck");
        if (interval.isNegative() || interval.isZero() || maxInterval.compareTo(interval) < 0 || batch < 1) {
            throw new IllegalArgumentException("interval > 0, maxInterval >= interval and batch >= 1 are required");
        }
    }

    /** The first poll of an order that has just been opened. */
    public Instant first(boolean statusPush, Instant now) {
        return now.plus(statusPush ? pushRecheck : interval);
    }

    /** The next poll after {@code attempts} polls that found nothing new. */
    public Instant next(boolean statusPush, int attempts, Instant now) {
        if (statusPush) {
            return now.plus(pushRecheck);
        }
        int doublings = Math.min(Math.max(attempts, 0), 30);
        Duration wait = interval.multipliedBy(1L << Math.min(doublings, 20));
        return now.plus(wait.compareTo(maxInterval) > 0 ? maxInterval : wait);
    }
}
