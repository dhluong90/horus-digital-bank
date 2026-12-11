package com.horus.bap.paymentsbff.application.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Sliding-window limit on step-up token submissions per tenant and customer. In memory, per service instance. */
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

    /** @return 0 when the request is allowed (and counted), else the seconds until the customer may try again */
    public long tryAcquire(String tenantId, String customerId) {
        Instant now = clock.instant();
        Deque<Instant> q = hits.computeIfAbsent(tenantId + ":" + customerId, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && !q.peekFirst().plus(window).isAfter(now)) {
                q.pollFirst();
            }
            if (q.size() >= max) {
                return Math.max(1, Duration.between(now, q.peekFirst().plus(window)).toSeconds() + 1);
            }
            q.addLast(now);
            return 0;
        }
    }
}
