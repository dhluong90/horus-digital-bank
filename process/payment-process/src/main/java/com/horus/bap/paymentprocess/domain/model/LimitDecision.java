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

    public LimitDecision withDetail(Detail d) {
        return new LimitDecision(ruleSet, ruleSetVersion, outcome, ruleId, d);
    }

    /**
     * The daily limit, what the customer had used before this payment, and the instant the day's total starts again. {@code perPayment} is
     * the limit for one payment (null when there is none) and {@code sendable} the most one payment can be now under every limit that
     * applies; {@code sendable} is null until a refusal has read those limits. {@code ownLimit} is true when {@code daily} is the limit the
     * customer set, lower than every other one.
     */
    public record Detail(Money daily, Money usedToday, Instant resetsAt, Money perPayment, Money sendable, boolean ownLimit) {

        public Detail(Money daily, Money usedToday, Instant resetsAt) {
            this(daily, usedToday, resetsAt, null, null, false);
        }

        /** What is left today: the limit less what was used, never below zero. */
        public Money remaining() {
            return usedToday.compareTo(daily) >= 0 ? Money.zero(daily.currency().getCurrencyCode()) : daily.minus(usedToday);
        }
    }
}
