package com.horus.bap.iam.application.service;

import java.time.Duration;
import java.util.List;

/**
 * The configured step-up values (bound from {@code horus.iam.step-up}).
 *
 * @param maxLockedChallenges locked challenges within {@code lockoutWindow} after which the customer may start no new one
 * @param actions             the actions a challenge may be bound to
 * @param methods             the methods offered; the first is the default
 * @param amountBoundActions  actions whose shown amount must equal the amount in the signed facts
 * @param currencyFact        the binding fact that holds the currency of those actions
 * @param amountFact          the binding fact that holds the amount in minor units of those actions
 */
public record StepUpPolicy(Duration challengeTtl, Duration tokenTtl, int maxAttempts, Duration rateWindow,
                           int maxChallengesPerWindow, Duration lockoutWindow, int maxLockedChallenges,
                           List<String> actions, List<String> methods, List<String> amountBoundActions,
                           String currencyFact, String amountFact) {

    public StepUpPolicy {
        actions = List.copyOf(actions);
        methods = List.copyOf(methods);
        amountBoundActions = List.copyOf(amountBoundActions);
    }
}
