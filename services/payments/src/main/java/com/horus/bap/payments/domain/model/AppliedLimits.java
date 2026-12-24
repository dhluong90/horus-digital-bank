package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.util.List;

/**
 * The limits {@code payments} keeps for one customer, payment type and channel, on top of what the caller's rule set allows: the
 * strictest bank cap for a day and for one payment, and the customer's own daily limit. Each is null when nothing is set.
 */
public record AppliedLimits(Money bankDaily, Money bankPerPayment, Money customerDaily) {

    /** The channel cap and the ALL cap both apply; the stricter of each wins (D-108). */
    public static AppliedLimits of(List<BankLimitCap> caps, Money customerDaily) {
        return new AppliedLimits(caps.stream().map(BankLimitCap::dailyLimit).min(Money::compareTo).orElse(null),
            caps.stream().map(BankLimitCap::perPaymentLimit).min(Money::compareTo).orElse(null), customerDaily);
    }

    /** The daily limit in force: the caller's, lowered by the bank's cap and by the customer's own limit. */
    public Money daily(Money ruleDaily) {
        return lower(lower(ruleDaily, bankDaily), customerDaily);
    }

    private static Money lower(Money a, Money b) {
        return b != null && b.compareTo(a) < 0 ? b : a;
    }
}
