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
 * @param tenantMaxLookups lookups all parties of one tenant may make in one window together; a stolen or scripted client that
 *                         rotates party ids still meets this ceiling (#390)
 * @param maxRechecksPerOrder how many times one order may ask the hub to re-check its proxy payee at submit (#384); past it the
 *                         submit is refused without calling the hub
 * @param tenantMaxSavedPayeeReads names read for saved payees of one tenant in one window without a name check (#744)
 * @param tenantMaxPlanReads the same for payments of plans, so a busy plan morning does not stop customers paying at that moment
 * @param directoryMethods profile method code of each {@code PROXY_DIRECTORY} method to the proxy type it resolves (#292)
 * @param onUsBankCodes    bank codes of this bank: a proxy resolved to one of them is on-us
 * @param qrMethods        profile method code of each {@code QR_DECODER} method to its {@code resolveWith} map: the proxy type found in
 *                         the payload to the directory method that resolves it (#293)
 */
public record ProxyLookupPolicy(Duration validity, int maxLookups, Duration window, Map<String, String> directoryMethods,
                                Set<String> onUsBankCodes, Map<String, Map<String, String>> qrMethods,
                                int tenantMaxLookups, int maxRechecksPerOrder, int tenantMaxSavedPayeeReads, int tenantMaxPlanReads) {

    /** Prefix no client-sent party id may carry: it is kept for counters of the service itself (#390). */
    public static final String RESERVED_PREFIX = "~";

    /** Party id under which the tenant-wide count is kept in the budget store; no real party id starts with a tilde. */
    public static final String TENANT_COUNTER = RESERVED_PREFIX + "tenant";

    /** The tenant-wide counts of names read without a name check (#744): apart from the customers' lookups, and plans apart from saved payees. */
    public static final String SAVED_PAYEE_COUNTER = RESERVED_PREFIX + "saved-payee";
    public static final String PLAN_COUNTER = RESERVED_PREFIX + "plan";

    /** Prefix of the per-order re-check counters in the budget store (#384). */
    public static final String RECHECK_PREFIX = RESERVED_PREFIX + "recheck:";

    /** Default of {@code maxRechecksPerOrder} when a caller does not set it. */
    public static final int DEFAULT_MAX_RECHECKS_PER_ORDER = 3;

    public ProxyLookupPolicy(Duration validity, int maxLookups, Duration window, Map<String, String> directoryMethods,
                             Set<String> onUsBankCodes, Map<String, Map<String, String>> qrMethods) {
        this(validity, maxLookups, window, directoryMethods, onUsBankCodes, qrMethods, Integer.MAX_VALUE);
    }

    public ProxyLookupPolicy(Duration validity, int maxLookups, Duration window, Map<String, String> directoryMethods,
                             Set<String> onUsBankCodes, Map<String, Map<String, String>> qrMethods, int tenantMaxLookups) {
        this(validity, maxLookups, window, directoryMethods, onUsBankCodes, qrMethods, tenantMaxLookups,
            DEFAULT_MAX_RECHECKS_PER_ORDER);
    }

    public ProxyLookupPolicy(Duration validity, int maxLookups, Duration window, Map<String, String> directoryMethods,
                             Set<String> onUsBankCodes, Map<String, Map<String, String>> qrMethods, int tenantMaxLookups, int maxRechecksPerOrder) {
        this(validity, maxLookups, window, directoryMethods, onUsBankCodes, qrMethods, tenantMaxLookups, maxRechecksPerOrder,
            Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    public ProxyLookupPolicy(Duration validity, int maxLookups, Duration window) {
        this(validity, maxLookups, window, Map.of(), Set.of(), Map.of());
    }

    public ProxyLookupPolicy(Duration validity, int maxLookups, Duration window, Map<String, String> directoryMethods,
                             Set<String> onUsBankCodes) {
        this(validity, maxLookups, window, directoryMethods, onUsBankCodes, Map.of());
    }

    public ProxyLookupPolicy {
        directoryMethods = Map.copyOf(directoryMethods);
        onUsBankCodes = Set.copyOf(onUsBankCodes);
        Map<String, Map<String, String>> copy = new java.util.LinkedHashMap<>();
        qrMethods.forEach((k, v) -> copy.put(k, Map.copyOf(v)));
        qrMethods = Map.copyOf(copy);
        Objects.requireNonNull(validity, "validity");
        Objects.requireNonNull(window, "window");
        if (maxLookups < 1) {
            throw new IllegalArgumentException("maxLookups must be at least 1");
        }
        if (tenantMaxLookups < 1) {
            throw new IllegalArgumentException("tenantMaxLookups must be at least 1");
        }
        if (maxRechecksPerOrder < 1) {
            throw new IllegalArgumentException("maxRechecksPerOrder must be at least 1");
        }
        if (tenantMaxSavedPayeeReads < 1 || tenantMaxPlanReads < 1) {
            throw new IllegalArgumentException("tenantMaxSavedPayeeReads and tenantMaxPlanReads must be at least 1");
        }
        if (window.toSeconds() < 1) {
            throw new IllegalArgumentException("window must be at least one second");
        }
    }

    /** The proxy type a directory method resolves, or empty when the method is not a proxy directory method. */
    public Optional<String> proxyType(String method) {
        return method == null ? Optional.empty() : Optional.ofNullable(directoryMethods.get(method));
    }

    /** The {@code resolveWith} map of a QR method, or empty when the method is not a QR method. */
    public Optional<Map<String, String>> resolveWith(String method) {
        return method == null ? Optional.empty() : Optional.ofNullable(qrMethods.get(method));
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
