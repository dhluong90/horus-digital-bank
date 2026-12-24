package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** An approved bank cap for one payment type and channel; {@link #ALL_CHANNELS} applies to every channel. */
public record BankLimitCap(
    String tenantId,
    String limitType,
    String channel,
    Money dailyLimit,
    Money perPaymentLimit,
    String changeId,
    String approvedBy,
    Instant approvedAt
) {

    public static final String ALL_CHANNELS = "ALL";

    /** What applies where two caps of one limit type and channel are stored: the lower of each figure, with the later approval. */
    public BankLimitCap strictest(BankLimitCap other) {
        BankLimitCap later = other.approvedAt.isAfter(approvedAt) ? other : this;
        return new BankLimitCap(tenantId, limitType, channel, lower(dailyLimit, other.dailyLimit), lower(perPaymentLimit, other.perPaymentLimit),
            later.changeId, later.approvedBy, later.approvedAt);
    }

    public BankLimitCap withLimitType(String type) {
        return new BankLimitCap(tenantId, type, channel, dailyLimit, perPaymentLimit, changeId, approvedBy, approvedAt);
    }

    private static Money lower(Money a, Money b) {
        return a.compareTo(b) <= 0 ? a : b;
    }
}
