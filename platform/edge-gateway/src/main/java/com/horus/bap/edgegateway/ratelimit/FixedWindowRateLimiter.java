package com.horus.bap.edgegateway.ratelimit;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory fixed-window counter per key. POC only: counters move to Redis in the MVP (catalogue, edge row). */
public class FixedWindowRateLimiter {

    private record Window(long startedAtMillis, int count) {
    }

    private final Clock clock;
    private final long windowMillis;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();

    public FixedWindowRateLimiter(Clock clock, long windowMillis) {
        this.clock = clock;
        this.windowMillis = windowMillis;
    }

    /** Returns 0 when the call is allowed, otherwise the seconds to wait. */
    public long tryAcquire(String key, int limit) {
        long now = clock.millis();
        long[] retryAfter = {0};
        windows.compute(key, (k, w) -> {
            if (w == null || now - w.startedAtMillis() >= windowMillis) {
                return new Window(now, 1);
            }
            if (w.count() >= limit) {
                retryAfter[0] = Math.max(1, (w.startedAtMillis() + windowMillis - now + 999) / 1000);
                return w;
            }
            return new Window(w.startedAtMillis(), w.count() + 1);
        });
        return retryAfter[0];
    }
}
