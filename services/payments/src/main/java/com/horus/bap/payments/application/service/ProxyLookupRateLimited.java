package com.horus.bap.payments.application.service;

/** The party has used its lookup budget for the current window (#364). Carries only the seconds to wait. */
public final class ProxyLookupRateLimited extends RuntimeException {

    private final long retryAfterSeconds;

    public ProxyLookupRateLimited(long retryAfterSeconds) {
        super("Too many lookups. Try again shortly.", null, false, false);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long retryAfterSeconds() {
        return retryAfterSeconds;
    }
}
