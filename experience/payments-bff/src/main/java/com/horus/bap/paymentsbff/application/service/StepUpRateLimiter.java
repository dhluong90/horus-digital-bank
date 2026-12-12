package com.horus.bap.paymentsbff.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Sliding-window limit on step-up tokens delivered per tenant and customer. In memory, per service instance. */
public final class StepUpRateLimiter {

    private final int max;
    private final Duration window;
    private final Clock clock;
    private final Map<String, Deque<Instant>> hits = new ConcurrentHashMap<>();

    public StepUpRateLimiter(int max, Duration window, Clock clock) {
        this.max = max;
        this.window = window;
        this.clock = clock;
    }

    /** @return 0 when the customer may send another token, else the seconds until they may */
    public long retryAfterSeconds(String tenantId, String customerId) {
        Instant now = clock.instant();
        Deque<Instant> q = hits.computeIfAbsent(tenantId + ":" + customerId, k -> new ArrayDeque<>());
        synchronized (q) {
            expire(q, now);
            if (q.size() >= max) {
                return Math.max(1, Duration.between(now, q.peekFirst().plus(window)).toSeconds() + 1);
            }
            return 0;
        }
    }

    /**
     * Counts a token that was delivered to the process. Tokens refused before delivery (not pending yet) do not count.
     *
     * @return the instant counted, to hand back to {@link #refund} when the call turns out to be a replay
     */
    public Instant record(String tenantId, String customerId) {
        Instant now = clock.instant();
        Deque<Instant> q = hits.computeIfAbsent(tenantId + ":" + customerId, k -> new ArrayDeque<>());
        synchronized (q) {
            expire(q, now);
            q.addLast(now);
        }
        return now;
    }

    /**
     * Gives back one count made by {@link #record}. A same-key replay returns a result the process already stored and tests no token, so
     * it must not spend the budget; a fresh attempt and a refused token are never refunded.
     */
    public void refund(String tenantId, String customerId, Instant counted) {
        Deque<Instant> q = hits.get(tenantId + ":" + customerId);
        if (q != null) {
            synchronized (q) {
                q.removeLastOccurrence(counted);
            }
        }
    }

    private void expire(Deque<Instant> q, Instant now) {
        while (!q.isEmpty() && !q.peekFirst().plus(window).isAfter(now)) {
            q.pollFirst();
        }
    }
}
