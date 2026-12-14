package com.horus.bap.payments.application.service;

import java.time.Duration;
import java.util.Objects;
import java.util.Set;

/**
 * What the bank profile decides about customer limits: the feature flag, the payment types a customer can limit, their currency, the
 * wait before a raise starts (D-104), and the iam step-up action a raise spends.
 */
public record CustomerLimitPolicy(boolean enabled, Set<String> limitTypes, String currency, Duration raiseWait, String raiseAction) {

    public CustomerLimitPolicy {
        Objects.requireNonNull(limitTypes, "limitTypes");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(raiseWait, "raiseWait");
        Objects.requireNonNull(raiseAction, "raiseAction");
        limitTypes = Set.copyOf(limitTypes);
        if (raiseWait.isNegative() || raiseWait.isZero()) {
            throw new IllegalArgumentException("the raise wait must be positive");
        }
    }
}
