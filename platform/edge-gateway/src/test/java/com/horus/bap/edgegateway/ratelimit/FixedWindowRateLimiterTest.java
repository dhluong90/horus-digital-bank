package com.horus.bap.edgegateway.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class FixedWindowRateLimiterTest {

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void allowsUpToTheLimitThenAsksToWait() {
        var clock = new MutableClock();
        var limiter = new FixedWindowRateLimiter(clock, 60_000);
        for (int i = 0; i < 3; i++) {
            assertEquals(0, limiter.tryAcquire("a", 3));
        }
        assertTrue(limiter.tryAcquire("a", 3) > 0);
        assertEquals(0, limiter.tryAcquire("b", 3), "another caller has its own budget");
    }

    @Test
    void budgetRenewsAfterTheWindow() {
        var clock = new MutableClock();
        var limiter = new FixedWindowRateLimiter(clock, 60_000);
        assertEquals(0, limiter.tryAcquire("a", 1));
        assertTrue(limiter.tryAcquire("a", 1) > 0);
        clock.advance(Duration.ofSeconds(61));
        assertEquals(0, limiter.tryAcquire("a", 1));
    }
}
