package com.horus.bap.payments.application.service;

import java.time.Duration;
import java.util.Objects;

/**
 * What the bank profile decides about Money Lock: the feature flag, the wait before an unlock completes (D-102, default 48 hours,
 * our choice and not a MAS rule), the iam step-up action an unlock spends and the lease a release claim holds and
 * how long a lock may stay {@code PLACING} before the sweeper checks the core for its lien.
 */
public record MoneyLockPolicy(boolean enabled, Duration unlockWait, String unlockAction, Duration releaseLease,
                              Duration placingStaleAfter) {

    public MoneyLockPolicy {
        Objects.requireNonNull(unlockWait, "unlockWait");
        Objects.requireNonNull(unlockAction, "unlockAction");
        Objects.requireNonNull(releaseLease, "releaseLease");
        Objects.requireNonNull(placingStaleAfter, "placingStaleAfter");
        if (unlockWait.isNegative() || unlockWait.isZero()) {
            throw new IllegalArgumentException("the unlock wait must be positive");
        }
    }
}
