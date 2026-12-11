package com.horus.bap.payments.application.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The configured controls of proxy lookups (#364): how long a lookup lives and the lookup budget of one party.
 * The window is fixed and aligned to the epoch, so every replica counts into the same window.
 *
 * @param directoryMethods profile method code of each {@code PROXY_DIRECTORY} method to the proxy type it resolves (#292)
 * @param onUsBankCodes    bank codes of this bank: a proxy resolved to one of them is on-us
 */
public record ProxyLookupPolicy(Duration validity, int maxLookups, Duration window, Map<String, String> directoryMethods,
                                Set<String> onUsBankCodes) {

    public ProxyLookupPolicy(Duration validity, int maxLookups, Duration window) {
        this(validity, maxLookups, window, Map.of(), Set.of());
    }

    public ProxyLookupPolicy {
        directoryMethods = Map.copyOf(directoryMethods);
        onUsBankCodes = Set.copyOf(onUsBankCodes);
        Objects.requireNonNull(validity, "validity");
        Objects.requireNonNull(window, "window");
        if (maxLookups < 1) {
            throw new IllegalArgumentException("maxLookups must be at least 1");
        }
        if (window.toSeconds() < 1) {
            throw new IllegalArgumentException("window must be at least one second");
        }
    }

    /** The proxy type a directory method resolves, or empty when the method is not a proxy directory method. */
    public Optional<String> proxyType(String method) {
        return method == null ? Optional.empty() : Optional.ofNullable(directoryMethods.get(method));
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
