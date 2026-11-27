package com.horus.bap.paymentprocess.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * The outcome of the limit rule set and the version that produced it. {@code detail} says how much of the daily limit
 * was used and when it resets; it is null when the rule set version in force does not state a limit.
 */
public record LimitDecision(String ruleSet, int ruleSetVersion, String outcome, String ruleId, Detail detail) {

    public LimitDecision(String ruleSet, int ruleSetVersion, String outcome, String ruleId) {
        this(ruleSet, ruleSetVersion, outcome, ruleId, null);
    }

    /** The daily limit, what the customer had used before this payment, and the instant the day's total starts again. */
    public record Detail(Money daily, Money usedToday, Instant resetsAt) {

        /** What is left today: the limit less what was used, never below zero. */
        public Money remaining() {
            return usedToday.compareTo(daily) >= 0 ? Money.zero(daily.currency().getCurrencyCode()) : daily.minus(usedToday);
        }
    }
}
