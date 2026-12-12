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
}
