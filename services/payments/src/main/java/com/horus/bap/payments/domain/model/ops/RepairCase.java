package com.horus.bap.payments.domain.model.ops;

import static com.horus.bap.payments.domain.model.ops.RepairRefused.Type.OUT_OF_DATE;
import static com.horus.bap.payments.domain.model.ops.RepairRefused.Type.CONFLICT;
import static com.horus.bap.payments.domain.model.ops.RepairRefused.Type.FORBIDDEN;
import static com.horus.bap.payments.domain.model.ops.RepairRefused.Type.UNPROCESSABLE;

import java.time.Duration;
import java.time.Instant;

/**
 * A payment that waits for people (#328, D-124, D-125, D-126). A maker claims it for a lease, checks the hub, and prepares one
 * action; a different person, a checker, approves or rejects it. The class keeps the rules; storage and calls to the hub live
 * elsewhere. Nothing here can send an order to the hub again (D-082): none of the four actions is a submission.
 *
 * <p>States: {@code OPEN} (maybe held under a lease), {@code AWAITING_APPROVAL} (prepared, waiting for a second person) and
 * {@code DONE}. A rejection returns the case to {@code OPEN}, unclaimed, with the reason kept.
 */
public record RepairCase(String tenantId, String caseId, String paymentId, String kind, String reasonCode, String reasonText,
                         Status status, String currency, long amountMinor, Instant openedAt,
                         String claimedBy, String claimedByName, Instant claimedAt, Instant leaseUntil,
                         Action preparedAction, String preparedBy, String preparedByName, Instant preparedAt, String preparedReasonCode,
                         String preparedNote, String preparedCheckId,
                         String decidedBy, String decidedByName, Instant decidedAt, Outcome outcome,
                         int rejectCount, String lastRejectReason, String lastRejectedBy, Instant lastRejectedAt,
                         boolean flaggedForSupervisor, long version) {

    public enum Status { OPEN, AWAITING_APPROVAL, DONE }

    /** What the maker prepares. RELEASE cancels an order the hub never took and gives the reservation back; the two RESOLVE actions need the hub's stored answer; RAISE_MONEY_CASE hands the payment to Payments Operations. */
    public enum Action { RELEASE, RESOLVE_SETTLED, RESOLVE_FAILED, RAISE_MONEY_CASE }

    public enum Outcome { RELEASED, SETTLED, FAILED, MONEY_CASE_RAISED, SUPERSEDED }

    public static RepairCase open(String tenantId, String caseId, String paymentId, String kind, String reasonCode, String reasonText,
                                  String currency, long amountMinor, Instant now) {
        return new RepairCase(tenantId, caseId, paymentId, kind, reasonCode, reasonText, Status.OPEN, currency, amountMinor, now,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, 0, null, null, null, false, 0);
    }

    /** Someone holds the case now: a claim whose lease has not run out. */
    public boolean heldAt(Instant now) {
        return status == Status.OPEN && claimedBy != null && leaseUntil != null && leaseUntil.isAfter(now);
    }

    /** A claim whose lease ran out: the case is free for any maker, and a checker may clear the old claim (D-124). */
    public boolean leaseLapsedAt(Instant now) {
        return status == Status.OPEN && claimedBy != null && leaseUntil != null && !leaseUntil.isAfter(now);
    }

    /** A maker claims the case for {@code lease}; the holder claiming again renews it. A checker cannot claim: the checker is the second person. */
    public RepairCase claim(OpsActor actor, Instant now, Duration lease) {
        if (!actor.has(OpsRole.MAKER)) {
            throw new RepairRefused(FORBIDDEN, "REPAIR_CLAIM_MAKER_ONLY", "Only a maker can claim a repair case.");
        }
        requireOpen();
        if (heldAt(now) && !claimedBy.equals(actor.id())) {
            throw new RepairRefused(CONFLICT, "REPAIR_CASE_HELD", "This case is held by " + claimedByName + " until " + leaseUntil + ".");
        }
        boolean same = claimedBy != null && claimedBy.equals(actor.id());
        return new Builder(this).claim(actor.id(), actor.name(), same && claimedAt != null ? claimedAt : now, now.plus(lease)).build();
    }

    /** The holder acts on the case; the activity renews the lease. A lapsed lease or another holder is refused. */
    public RepairCase requireHolderAndRenew(OpsActor actor, Instant now, Duration lease) {
        requireOpen();
        if (!heldAt(now) || !claimedBy.equals(actor.id())) {
            throw new RepairRefused(CONFLICT, "REPAIR_LEASE_REQUIRED", "Claim this case first; you do not hold it now.");
        }
        return new Builder(this).claim(claimedBy, claimedByName, claimedAt, now.plus(lease)).build();
    }

    /** The holder gives the case up, or a checker clears a lease that has run out. Returns the case unclaimed. */
    public RepairCase releaseLease(OpsActor actor, Instant now) {
        requireOpen();
        if (claimedBy == null) {
            throw new RepairRefused(CONFLICT, "REPAIR_NOT_CLAIMED", "This case is not claimed.");
        }
        boolean holder = claimedBy.equals(actor.id());
        boolean checkerOfLapsed = actor.has(OpsRole.CHECKER) && leaseLapsedAt(now);
        if (!holder && !checkerOfLapsed) {
            throw new RepairRefused(FORBIDDEN, "REPAIR_LEASE_NOT_YOURS",
                    "Only the holder can release a lease; a checker can release one that has run out.");
        }
        return new Builder(this).claim(null, null, null, null).build();
    }

    /** Whether releasing the lease for this person is a checker clearing someone else's lapsed lease (audited as such). */
    public boolean isCheckerClearing(OpsActor actor) {
        return claimedBy != null && !claimedBy.equals(actor.id());
    }

    public RepairCase prepared(OpsActor actor, Action action, String reasonCode, String note, String checkId, Instant now) {
        if (!actor.has(OpsRole.MAKER)) {
            throw new RepairRefused(FORBIDDEN, "REPAIR_PREPARE_MAKER_ONLY", "Only a maker can prepare a repair.");
        }
        Builder b = new Builder(this);
        b.status = Status.AWAITING_APPROVAL;
        b.preparedAction = action;
        b.preparedBy = actor.id();
        b.preparedByName = actor.name();
        b.preparedAt = now;
        b.preparedReasonCode = reasonCode;
        b.preparedNote = note;
        b.preparedCheckId = checkId;
        b.claim(null, null, null, null);
        return b.build();
    }

    /**
     * This case, when it is still the one the checker read: every change of a case gives it a new version, so a proposal prepared anew
     * is never decided by someone who read the earlier one. A caller that names no version gets the case as it is.
     */
    public RepairCase asRead(Long readVersion) {
        if (readVersion != null && readVersion != version) {
            throw new RepairRefused(OUT_OF_DATE, "VERSION_CONFLICT", "Case " + caseId + " changed after it was read. Read it again before deciding.");
        }
        return this;
    }

    /** The second person approves: never the one who prepared (four eyes), and always a checker. */
    public RepairCase approved(OpsActor checker, Outcome result, Instant now) {
        requireAwaiting();
        requireSecondPerson(checker);
        Builder b = new Builder(this);
        b.status = Status.DONE;
        b.decidedBy = checker.id();
        b.decidedByName = checker.name();
        b.decidedAt = now;
        b.outcome = result;
        return b.build();
    }

    /** A rejection returns the case to the queue, unclaimed, with the reason kept (D-125); the second one flags it for the checker's supervisor. */
    public RepairCase rejected(OpsActor checker, String reason, Instant now, int flagAfter) {
        requireAwaiting();
        requireSecondPerson(checker);
        Builder b = new Builder(this);
        b.status = Status.OPEN;
        b.preparedAction = null;
        b.preparedBy = null;
        b.preparedByName = null;
        b.preparedAt = null;
        b.preparedReasonCode = null;
        b.preparedNote = null;
        b.preparedCheckId = null;
        b.rejectCount = rejectCount + 1;
        b.lastRejectReason = reason;
        b.lastRejectedBy = checker.id();
        b.lastRejectedAt = now;
        b.flagged = flaggedForSupervisor || b.rejectCount >= flagAfter;
        return b.build();
    }

    /** The order ended some other way (the hub told us): nothing is left to repair. */
    public RepairCase superseded(Instant now) {
        Builder b = new Builder(this);
        b.status = Status.DONE;
        b.decidedAt = now;
        b.outcome = Outcome.SUPERSEDED;
        b.claim(null, null, null, null);
        return b.build();
    }

    private void requireSecondPerson(OpsActor checker) {
        if (!checker.has(OpsRole.CHECKER)) {
            throw new RepairRefused(FORBIDDEN, "REPAIR_CHECKER_ONLY", "Only a checker can approve or reject a repair.");
        }
        if (checker.id().equals(preparedBy)) {
            throw new RepairRefused(UNPROCESSABLE, "FOUR_EYES_REQUIRED", "The approver must be a different person from the one who prepared the repair.");
        }
    }

    private void requireOpen() {
        if (status != Status.OPEN) {
            throw new RepairRefused(CONFLICT, "REPAIR_STATE_CONFLICT", "Case " + caseId + " is " + status + ".");
        }
    }

    private void requireAwaiting() {
        if (status != Status.AWAITING_APPROVAL) {
            throw new RepairRefused(CONFLICT, "REPAIR_STATE_CONFLICT", "Case " + caseId + " is " + status + ", not waiting for approval.");
        }
    }

    private static final class Builder {
        Status status;
        String claimedBy, claimedByName, preparedBy, preparedByName, preparedReasonCode, preparedNote, preparedCheckId, decidedBy,
                decidedByName, lastRejectReason, lastRejectedBy;
        Instant claimedAt, leaseUntil, preparedAt, decidedAt, lastRejectedAt;
        Action preparedAction;
        Outcome outcome;
        int rejectCount;
        boolean flagged;
        private final RepairCase o;

        Builder(RepairCase o) {
            this.o = o;
            status = o.status;
            claimedBy = o.claimedBy;
            claimedByName = o.claimedByName;
            claimedAt = o.claimedAt;
            leaseUntil = o.leaseUntil;
            preparedAction = o.preparedAction;
            preparedBy = o.preparedBy;
            preparedByName = o.preparedByName;
            preparedAt = o.preparedAt;
            preparedReasonCode = o.preparedReasonCode;
            preparedNote = o.preparedNote;
            preparedCheckId = o.preparedCheckId;
            decidedBy = o.decidedBy;
            decidedByName = o.decidedByName;
            decidedAt = o.decidedAt;
            outcome = o.outcome;
            rejectCount = o.rejectCount;
            lastRejectReason = o.lastRejectReason;
            lastRejectedBy = o.lastRejectedBy;
            lastRejectedAt = o.lastRejectedAt;
            flagged = o.flaggedForSupervisor;
        }

        Builder claim(String by, String name, Instant at, Instant until) {
            claimedBy = by;
            claimedByName = name;
            claimedAt = at;
            leaseUntil = until;
            return this;
        }

        RepairCase build() {
            return new RepairCase(o.tenantId, o.caseId, o.paymentId, o.kind, o.reasonCode, o.reasonText, status, o.currency,
                    o.amountMinor, o.openedAt, claimedBy, claimedByName, claimedAt, leaseUntil, preparedAction, preparedBy,
                    preparedByName, preparedAt, preparedReasonCode, preparedNote, preparedCheckId, decidedBy, decidedByName,
                    decidedAt, outcome, rejectCount, lastRejectReason, lastRejectedBy, lastRejectedAt, flagged, o.version);
        }
    }
}
