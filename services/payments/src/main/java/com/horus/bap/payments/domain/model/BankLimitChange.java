package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Objects;

/** A proposed bank cap that a second operator must approve before it applies (maker-checker, #299). */
public record BankLimitChange(
    String tenantId,
    String changeId,
    String limitType,
    String channel,
    Money dailyLimit,
    Money perPaymentLimit,
    BankLimitChangeStatus status,
    String reason,
    String proposedBy,
    Instant proposedAt,
    String decidedBy,
    Instant decidedAt,
    String decisionReason,
    long version
) {

    public BankLimitChange {
        requireText(tenantId, "tenantId");
        requireText(changeId, "changeId");
        requireText(limitType, "limitType");
        requireText(channel, "channel");
        requireText(reason, "reason");
        requireText(proposedBy, "proposedBy");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(proposedAt, "proposedAt");
        if (!dailyLimit.currency().equals(perPaymentLimit.currency())) {
            throw new IllegalArgumentException("daily and per-payment limits must be in the same currency");
        }
        if (dailyLimit.minorUnits() <= 0 || perPaymentLimit.minorUnits() <= 0) {
            throw new IllegalArgumentException("limits must be greater than zero");
        }
        if (perPaymentLimit.minorUnits() > dailyLimit.minorUnits()) {
            throw new IllegalArgumentException("the per-payment limit cannot exceed the daily limit");
        }
    }

    public static BankLimitChange propose(String tenantId, String changeId, String limitType, String channel,
                                          Money dailyLimit, Money perPaymentLimit, String reason, String maker, Instant now) {
        String ch = channel == null || channel.isBlank() ? BankLimitCap.ALL_CHANNELS : channel.trim().toUpperCase();
        return new BankLimitChange(tenantId, changeId, limitType, ch, dailyLimit,
            perPaymentLimit, BankLimitChangeStatus.PENDING_APPROVAL, reason == null ? null : reason.trim(), maker, now,
            null, null, null, 1L);
    }

    /** The same change under the limit's own name, for one stored under another name of the type. */
    public BankLimitChange withLimitType(String type) {
        return type.equals(limitType) ? this : new BankLimitChange(tenantId, changeId, type, channel, dailyLimit, perPaymentLimit, status, reason,
            proposedBy, proposedAt, decidedBy, decidedAt, decisionReason, version);
    }

    public boolean isPending() {
        return status == BankLimitChangeStatus.PENDING_APPROVAL;
    }

    public BankLimitChange approve(String checker, Instant now) {
        return decide(BankLimitChangeStatus.APPROVED, checker, null, now);
    }

    public BankLimitChange reject(String checker, String why, Instant now) {
        return decide(BankLimitChangeStatus.REJECTED, checker, why, now);
    }

    private BankLimitChange decide(BankLimitChangeStatus next, String checker, String why, Instant now) {
        if (!isPending()) {
            throw new IllegalStateException("Change " + changeId + " is " + status);
        }
        if (proposedBy.equals(checker)) {
            throw new IllegalArgumentException("Checker must differ from maker");
        }
        return new BankLimitChange(tenantId, changeId, limitType, channel, dailyLimit, perPaymentLimit, next, reason,
            proposedBy, proposedAt, checker, now, why == null ? null : why.trim(), version + 1);
    }

    private static void requireText(String v, String name) {
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}
