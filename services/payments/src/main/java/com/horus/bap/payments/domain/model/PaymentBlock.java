package com.horus.bap.payments.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Operator payment block applied immediately and approved afterwards by a second operator;
 * an unapproved block lapses once {@code expiresAt} is reached (W19, D-065).
 */
public record PaymentBlock(
    String tenantId,
    String blockId,
    String partyId,
    String paymentType,
    BlockStatus status,
    String reason,
    String createdBy,
    Instant createdAt,
    Instant expiresAt,
    String approvedBy,
    Instant approvedAt,
    String liftedBy,
    Instant liftedAt,
    String liftedReason,
    long version,
    BlockNames names
) {

    private static final Duration SAME_END = Duration.ofMinutes(1);

    public PaymentBlock {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (blockId == null || blockId.isBlank()) {
            throw new IllegalArgumentException("blockId is required");
        }
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("reason is required");
        }
        if (createdBy == null || createdBy.isBlank()) {
            throw new IllegalArgumentException("createdBy is required");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(createdAt, "createdAt");
        Objects.requireNonNull(expiresAt, "expiresAt");
        names = names == null ? BlockNames.NONE : names;
    }

    public static PaymentBlock create(
        String tenantId,
        String blockId,
        String partyId,
        String paymentType,
        String reason,
        String createdBy,
        Instant now,
        Instant expiresAt
    ) {
        if (!expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be after creation time");
        }
        return new PaymentBlock(
            tenantId,
            blockId,
            blankToNull(partyId),
            blankToNull(paymentType),
            BlockStatus.PENDING_APPROVAL,
            reason.trim(),
            createdBy,
            now,
            expiresAt,
            null,
            null,
            null,
            null,
            null,
            1L,
            BlockNames.NONE
        );
    }

    /** @return the same block, for the payment type under this name */
    public PaymentBlock named(String type) {
        return new PaymentBlock(tenantId, blockId, partyId, type, status, reason, createdBy, createdAt, expiresAt, approvedBy, approvedAt,
            liftedBy, liftedAt, liftedReason, version, names);
    }

    /** @return the same block with these names on it */
    public PaymentBlock withNames(BlockNames next) {
        return new PaymentBlock(tenantId, blockId, partyId, paymentType, status, reason, createdBy, createdAt, expiresAt, approvedBy, approvedAt,
            liftedBy, liftedAt, liftedReason, version, next);
    }

    /**
     * @return true when this block already stops everything a new block of the customer on this type (null: every type) would stop, for as
     *     long. A block still waiting for approval counts only if it ends no earlier than the new one, give or take a minute: the same
     *     request sent twice ends a moment later the second time. An approved block always counts
     */
    public boolean alreadyStops(String targetPartyId, String targetPaymentType, Instant targetEnd, Instant now) {
        return isEffectiveAt(now) && targetPartyId.equals(partyId) && (paymentType == null || paymentType.equals(targetPaymentType))
            && (status == BlockStatus.APPROVED || !expiresAt.isBefore(targetEnd.minus(SAME_END)));
    }

    public boolean appliesTo(String targetPartyId, String targetPaymentType) {
        boolean partyMatches = partyId == null || partyId.equals(targetPartyId);
        boolean typeMatches = paymentType == null || targetPaymentType == null || paymentType.equals(targetPaymentType);
        return partyMatches && typeMatches;
    }

    public boolean isEffectiveAt(Instant now) {
        return status == BlockStatus.APPROVED
            || (status == BlockStatus.PENDING_APPROVAL && now.isBefore(expiresAt));
    }

    public boolean hasLapsedAt(Instant now) {
        return status == BlockStatus.PENDING_APPROVAL && !now.isBefore(expiresAt);
    }

    public PaymentBlock lapse() {
        if (status != BlockStatus.PENDING_APPROVAL) {
            throw new IllegalStateException("Only pending blocks can lapse, was " + status);
        }
        return new PaymentBlock(
            tenantId, blockId, partyId, paymentType, BlockStatus.LAPSED, reason,
            createdBy, createdAt, expiresAt, approvedBy, approvedAt, liftedBy, liftedAt, liftedReason, version + 1, names
        );
    }

    public PaymentBlock approve(String checker, String checkerName, Instant now) {
        if (status != BlockStatus.PENDING_APPROVAL) {
            throw new IllegalStateException("Block " + blockId + " is " + status + " and cannot be approved");
        }
        if (createdBy.equals(checker)) {
            throw new IllegalArgumentException("Checker must differ from maker");
        }
        return new PaymentBlock(
            tenantId, blockId, partyId, paymentType, BlockStatus.APPROVED, reason,
            createdBy, createdAt, expiresAt, checker, now, liftedBy, liftedAt, liftedReason, version + 1,
            names.approvedBy(checkerName)
        );
    }

    public PaymentBlock lift(String actor, String actorName, String liftReason, Instant now) {
        if (status != BlockStatus.PENDING_APPROVAL && status != BlockStatus.APPROVED) {
            throw new IllegalStateException("Block " + blockId + " is already " + status);
        }
        return new PaymentBlock(
            tenantId, blockId, partyId, paymentType, BlockStatus.LIFTED, reason,
            createdBy, createdAt, expiresAt, approvedBy, approvedAt, actor, now, blankToNull(liftReason), version + 1,
            names.liftedBy(actorName)
        );
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
