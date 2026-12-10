package com.horus.bap.payments.application.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * The configured controls of proxy lookups (#364): how long a lookup lives and the lookup budget of one party.
 * The window is fixed and aligned to the epoch, so every replica counts into the same window.
 */
public record ProxyLookupPolicy(Duration validity, int maxLookups, Duration window) {

    public ProxyLookupPolicy {
        Objects.requireNonNull(validity, "validity");
        Objects.requireNonNull(window, "window");
        if (maxLookups < 1) {
            throw new IllegalArgumentException("maxLookups must be at least 1");
        }
        if (window.toSeconds() < 1) {
            throw new IllegalArgumentException("window must be at least one second");
        }
    }

    /** The start of the counting window that holds {@code now}. */
    public Instant windowStart(Instant now) {
        long size = window.toSeconds();
        long second = now.getEpochSecond();
        return Instant.ofEpochSecond(second - Math.floorMod(second, size));
    }

    /** Whole seconds until the window that holds {@code now} ends, at least one. */
    public long secondsToWindowEnd(Instant now) {
        Instant end = windowStart(now).plus(window);
        long millis = Duration.between(now, end).toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }
}
