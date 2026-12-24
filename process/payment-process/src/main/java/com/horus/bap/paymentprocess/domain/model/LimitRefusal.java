package com.horus.bap.paymentprocess.domain.model;

import com.horus.bap.commons.money.Money;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * A refusal by a limit, named after the limit that binds, with the figures the customer may be shown (#628). The rule set, the bank's caps
 * and the customer's own limit all apply, so each figure is the lowest of them. {@code figures} is null when they are not known: the payment
 * stays refused and nothing is said about amounts, rather than something wrong.
 */
public record LimitRefusal(String reasonCode, String reasonMessage, Figures figures) {

    public static final String DAILY = "LIMIT_EXCEEDED";
    public static final String PER_PAYMENT = "PER_PAYMENT_LIMIT_EXCEEDED";

    /**
     * {@code perPayment} is null when no limit for one payment applies; {@code sendable} is the most one payment can be now;
     * {@code ownLimit} is true when {@code daily} is the limit the customer set, lower than the bank's.
     */
    public record Figures(Money daily, Money used, Money perPayment, Money sendable, boolean ownLimit) {
    }

    /** What the rule set gave: its limits, and the day's orders without this payment. */
    public record RuleLimits(Money daily, Money perPayment, Money ordersToday) {
    }

    /** @param position what payments holds, or null when it could not be read */
    public static LimitRefusal of(String reasonCode, String reasonMessage, Money amount, RuleLimits rule, LimitPosition position) {
        LimitRefusal asRefused = new LimitRefusal(reasonCode, reasonMessage, null);
        if (!(DAILY.equals(reasonCode) || PER_PAYMENT.equals(reasonCode)) || position == null || rule.daily() == null
                || !sameCurrency(amount, rule, position)) {
            return asRefused;
        }
        Money bankDaily = lowest(rule.daily(), position.bankDaily());
        Money daily = lowest(bankDaily, position.customerDaily());
        Money used = position.reserved();
        if (rule.ordersToday() != null && rule.ordersToday().compareTo(used) > 0) {
            // The day's orders may include some that have reserved nothing yet: the amount offered is then lower than possible, never higher.
            used = rule.ordersToday();
        }
        Money left = used.compareTo(daily) >= 0 ? Money.zero(amount.currency().getCurrencyCode()) : daily.minus(used);
        Money perPayment = lowest(rule.perPayment(), position.bankPerPayment());
        Money sendable = lowest(left, perPayment);
        if (amount.compareTo(sendable) <= 0) {
            // A limit was raised or the day turned since the refusal: no figure read now explains it.
            return asRefused;
        }
        // The limit that leaves the customer less is the one named; at the same amount the one that refused keeps its name.
        int less = perPayment == null ? 1 : perPayment.compareTo(left);
        String code = less == 0 ? reasonCode : less < 0 ? PER_PAYMENT : DAILY;
        String message = code.equals(reasonCode) ? reasonMessage : PER_PAYMENT.equals(code)
                ? "This payment is over the " + display(perPayment) + " limit for a single payment of this type."
                : "This payment is over your daily limit of " + display(daily) + " for this type of payment. You have " + display(left)
                        + " left today.";
        return new LimitRefusal(code, message, new Figures(daily, used, perPayment, sendable, daily.compareTo(bankDaily) < 0));
    }

    private static boolean sameCurrency(Money amount, RuleLimits rule, LimitPosition p) {
        return Stream.of(rule.daily(), rule.perPayment(), rule.ordersToday(), p.reserved(), p.bankDaily(), p.bankPerPayment(), p.customerDaily())
                .filter(Objects::nonNull).allMatch(m -> m.currency().equals(amount.currency()));
    }

    private static Money lowest(Money... limits) {
        return Stream.of(limits).filter(Objects::nonNull).min(Money::compareTo).orElse(null);
    }

    private static String display(Money m) {
        return String.format(Locale.ROOT, "%s %,.2f", m.currency().getCurrencyCode(), m.amount());
    }
}
