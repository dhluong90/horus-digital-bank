package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * A proposal to switch a payment type off or on again for every customer. A second operator must approve it before it applies
 * (maker-checker, #305).
 *
 * @param lifts the change ids of the stops a request to resume is meant to lift; empty for a request to stop
 */
public record KillSwitchChange(
    String tenantId,
    String changeId,
    String paymentType,
    boolean switchOff,
    KillSwitchChangeStatus status,
    String reason,
    String proposedBy,
    Instant proposedAt,
    String decidedBy,
    Instant decidedAt,
    String decisionReason,
    long version,
    List<String> lifts
) {

    public KillSwitchChange {
        requireText(tenantId, "tenantId");
        requireText(changeId, "changeId");
        requireText(paymentType, "paymentType");
        requireText(reason, "reason");
        requireText(proposedBy, "proposedBy");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(proposedAt, "proposedAt");
        lifts = List.copyOf(lifts);
    }

    public static KillSwitchChange propose(String tenantId, String changeId, String paymentType, boolean switchOff,
                                           String reason, String maker, Instant now, List<String> lifts) {
        return new KillSwitchChange(tenantId, changeId, paymentType == null ? null : paymentType.trim(), switchOff,
            KillSwitchChangeStatus.PENDING_APPROVAL, reason == null ? null : reason.trim(), maker, now, null, null, null, 1L, lifts);
    }

    public boolean isPending() {
        return status == KillSwitchChangeStatus.PENDING_APPROVAL;
    }

    public KillSwitchChange approve(String checker, Instant now) {
        return decide(KillSwitchChangeStatus.APPROVED, checker, null, now);
    }

    public KillSwitchChange reject(String checker, String why, Instant now) {
        return decide(KillSwitchChangeStatus.REJECTED, checker, why, now);
    }

    /** The same change, read under another name of its payment type. */
    public KillSwitchChange named(String type) {
        return new KillSwitchChange(tenantId, changeId, type, switchOff, status, reason, proposedBy, proposedAt, decidedBy, decidedAt,
            decisionReason, version, lifts);
    }

    private KillSwitchChange decide(KillSwitchChangeStatus next, String checker, String why, Instant now) {
        if (!isPending()) {
            throw new IllegalStateException("Change " + changeId + " is " + status);
        }
        if (proposedBy.equals(checker)) {
            throw new IllegalArgumentException("Checker must differ from maker");
        }
        return new KillSwitchChange(tenantId, changeId, paymentType, switchOff, next, reason, proposedBy, proposedAt, checker,
            now, why == null ? null : why.trim(), version + 1, lifts);
    }

    private static void requireText(String v, String name) {
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
    }
}
