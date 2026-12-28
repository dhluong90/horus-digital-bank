package com.horus.bap.payments.domain.model.v2;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A Payment Order v2 (ADR-0008, ADR-0009). Immutable: every transition returns a {@link Change} with the new order and the
 * event types it emits, in order. The creditor is kept as the request gave it; only {@code kind} and the account fields
 * are read here.
 */
public record PaymentOrderV2(String tenantId, String paymentId, String paymentType, String partyId, String payeeId,
                             String debtorAccountId, Money amount, Map<String, Object> creditor, String remittance,
                             String creditorReference, String uetr, String endToEndId, LocalDate requestedExecutionDate,
                             LocalDate businessDate, OrderStateV2 status, boolean hubPending, String limitReservationId,
                             String holdReference, Boolean holdConsumedByHub, boolean holdReleased, SubmissionV2 submission,
                             String reasonCode, String reasonMessage, String isoReasonCode, String creditorDisplayName,
                             String authorisationRef, String authMethod, Instant signedAt, Instant createdAt, Instant updatedAt,
                             Instant authorisedAt, Instant settledAt) {

    /** Reason of a "not found" that is final (D-083). */
    public static final String NOT_RECEIVED_BY_HUB = "NOT_RECEIVED_BY_HUB";
    /** What a customer and every event see for a sanctions or fraud block. */
    public static final String PAYMENT_BLOCKED = "PAYMENT_BLOCKED";

    public PaymentOrderV2 {
        creditor = creditor == null ? Map.of() : Map.copyOf(creditor);
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("amount must be positive");
        }
    }

    /** The new order and the events of the transition; no events means nothing changed. */
    public record Change(PaymentOrderV2 order, OrderStateV2 previous, List<String> events) {
        public boolean changed() {
            return !events.isEmpty();
        }
    }

    /** A transition the state table does not allow. */
    public static final class IllegalTransition extends RuntimeException {
        public IllegalTransition(String message) {
            super(message);
        }
    }

    public static PaymentOrderV2 create(String tenantId, String paymentId, String paymentType, String partyId, String payeeId,
                                        String debtorAccountId, Money amount, Map<String, Object> creditor, String remittance,
                                        String creditorReference, String uetr, String endToEndId, LocalDate requestedExecutionDate,
                                        LocalDate businessDate, Instant now) {
        // A later order counts toward the daily total of the day it runs, not of the day it was made.
        boolean later = requestedExecutionDate != null && requestedExecutionDate.isAfter(businessDate);
        return new PaymentOrderV2(tenantId, paymentId, paymentType, partyId, payeeId, debtorAccountId, amount, creditor, remittance,
                creditorReference, uetr, endToEndId, requestedExecutionDate, later ? requestedExecutionDate : businessDate,
                later ? OrderStateV2.SCHEDULED : OrderStateV2.INITIATED, false, null, null, null, false, null, null, null, null,
                null, null, null, null, now, now, null, null);
    }

    public String creditorKind() {
        Object kind = creditor.get("kind");
        return kind == null ? null : kind.toString();
    }

    public String creditorField(String name) {
        Object v = creditor.get(name);
        return v == null ? null : v.toString();
    }

    // ---- channel transitions --------------------------------------------------------------------------------------

    public Change move(OrderStateV2 target, String event, Instant now) {
        return to(target, now).change(this, event);
    }

    public Change validated(String displayName, Instant now) {
        Builder b = to(OrderStateV2.VALIDATED, now);
        if (displayName != null) {
            b.creditorDisplayName = displayName;
        }
        return b.change(this, status == OrderStateV2.PENDING_REVIEW ? "payments.order.screened.v2" : "payments.order.validated.v2");
    }

    /**
     * The customer was asked before the payment's day (D-122). Only an order still waiting for its day can be asked then, because an order
     * is activated on its day or later, so no check of the day was made yet. {@code updatedAt} is when the order moved to PENDING_AUTH.
     */
    public boolean askedBeforeItsDay(ZoneId businessZone) {
        return status == OrderStateV2.PENDING_AUTH && requestedExecutionDate != null
                && updatedAt.atZone(businessZone).toLocalDate().isBefore(requestedExecutionDate);
    }

    /** Still before the start on its day: it waits for the day, or for the customer's confirmation asked before it. */
    public boolean waitsForItsDay(ZoneId businessZone) {
        return status == OrderStateV2.SCHEDULED || askedBeforeItsDay(businessZone);
    }

    /** The customer changed the amount before the order started. Nothing was reserved, held or checked yet. */
    public PaymentOrderV2 withAmount(Money newAmount, Instant now) {
        if (status != OrderStateV2.SCHEDULED) {
            throw new IllegalTransition("order " + paymentId + " is " + status + "; its amount cannot change");
        }
        Builder b = new Builder(this);
        b.amount = newAmount;
        b.updatedAt = now;
        return b.build();
    }

    /** A new order of a plan that carries the approval the customer gave for the whole plan (D-122). */
    public PaymentOrderV2 approvedWith(String ref, String method, Instant at) {
        Builder b = new Builder(this);
        b.authorisationRef = ref;
        b.authMethod = method;
        b.signedAt = at;
        return b.build();
    }

    /** The customer confirmed. An order asked before its day goes back to waiting for it, and every check still runs on the day. */
    public Change signed(String ref, String method, Instant signedAt, ZoneId businessZone, Instant now) {
        Builder b = to(askedBeforeItsDay(businessZone) ? OrderStateV2.SCHEDULED : OrderStateV2.VALIDATED, now);
        b.authorisationRef = ref;
        b.authMethod = method;
        b.signedAt = signedAt != null ? signedAt : now;
        return b.change(this, "payments.order.signed.v2");
    }

    public Change blocked(String internalReason, Instant now) {
        Builder b = to(OrderStateV2.BLOCKED, now);
        b.reasonCode = PAYMENT_BLOCKED;
        b.reasonMessage = internalReason;
        return b.change(this, "payments.order.blocked.v2");
    }

    public Change rejected(String code, String message, Instant now) {
        Builder b = to(OrderStateV2.REJECTED, now);
        b.reasonCode = code;
        b.reasonMessage = message;
        return b.change(this, "payments.order.rejected.v2");
    }

    /** The execution date came: SCHEDULED to INITIATED, and every check runs again from the start. */
    public Change activated(Instant now) {
        return to(OrderStateV2.INITIATED, now).change(this, "payments.order.activated.v2");
    }

    /** The customer cancelled a scheduled order before its date. Nothing was reserved or held, so nothing is released. */
    public Change cancelled(String code, Instant now) {
        Builder b = to(OrderStateV2.REJECTED, now);
        b.reasonCode = code;
        return b.change(this, "payments.order.cancelled.v2");
    }

    public Change expired(Instant now) {
        Builder b = to(OrderStateV2.EXPIRED, now);
        b.reasonCode = "AUTHORISATION_EXPIRED";
        return b.change(this, "payments.order.expired.v2");
    }

    /**
     * The customer is asked to confirm. The order keeps its limit reservation from here on (#716), so that every end of the order gives it
     * back; null when the caller names none, as before contract 0.39.0.
     */
    public Change awaitingCustomer(String reservationId, Instant now) {
        Builder b = to(OrderStateV2.PENDING_AUTH, now);
        if (reservationId != null) {
            b.limitReservationId = reservationId;
        }
        return b.change(this, "payments.order.pending-auth.v2");
    }

    public Change authorised(String reservationId, String hold, Instant now) {
        Builder b = to(OrderStateV2.AUTHORISED, now);
        b.limitReservationId = reservationId;
        b.holdReference = hold;
        b.authorisedAt = now;
        return b.change(this, "payments.order.authorised.v3");
    }

    // ---- hub transitions ------------------------------------------------------------------------------------------

    /** Records the claim of the single submission. Only an AUTHORISED order with no submission may be submitted. */
    public PaymentOrderV2 submitting(String key, String serviceLevel, Instant validUntil, Instant now) {
        if (status != OrderStateV2.AUTHORISED || submission != null) {
            throw new IllegalTransition("order " + paymentId + " is " + status + " and cannot be submitted");
        }
        Builder b = new Builder(this);
        b.submission = SubmissionV2.started(key, serviceLevel, validUntil, now);
        b.updatedAt = now;
        return b.build();
    }

    /** The hub said nothing was sent (503): the claim is undone so the same call may be repeated. */
    public PaymentOrderV2 submissionUndone(Instant now) {
        Builder b = new Builder(this);
        b.submission = null;
        b.updatedAt = now;
        return b.build();
    }

    /** The submit call timed out (504): the outcome is not known and is resolved by status query only. */
    public Change unconfirmed(Instant now) {
        Builder b = new Builder(this);
        b.submission = submission.withState(SubmissionV2.State.UNCONFIRMED);
        b.updatedAt = now;
        return new Change(b.build(), status, List.of());
    }

    /** The hub refused the submission (422): final for this order (D-082). */
    public Change refusedByHub(String code, String message, String iso, String hubReference, Instant now) {
        Builder b = to(OrderStateV2.FAILED, now);
        b.submission = submission.withStatus(HubStatus.RJCT, hubReference, null, now);
        b.reasonCode = code;
        b.reasonMessage = message;
        b.isoReasonCode = iso;
        b.hubPending = false;
        return b.change(this, "payments.order.failed.v2");
    }

    /**
     * Applies a hub status with the ranking of ADR-0008: a status ranked below the last one applied changes nothing, RJCT is
     * final before settlement, and between ACCP and PDNG the higher {@code hubSequence} (else the later {@code statusAt})
     * wins.
     */
    public Change applyHub(HubUpdate u, Instant now) {
        HubStatus s = u.status();
        if (s == HubStatus.NOT_FOUND || !status.acceptsHubStatus() && status != OrderStateV2.SETTLED) {
            return unchanged();
        }
        HubStatus last = submission == null ? null : submission.hubStatus();
        int lastRank = HubStatus.rankOf(last).rank();
        Builder b = new Builder(this);
        b.updatedAt = now;
        if (u.holdConsumedByHub() != null && holdReference != null) {
            b.holdConsumedByHub = u.holdConsumedByHub();
        }
        SubmissionV2 base = submission != null ? submission
                : SubmissionV2.started(null, null, null, now).withState(SubmissionV2.State.ACKNOWLEDGED);
        List<String> events = new ArrayList<>();
        switch (s) {
            case RETURNED -> {
                if (status != OrderStateV2.SETTLED) {
                    return unchanged();
                }
                b.status = OrderStateV2.RETURNED;
                b.reasonCode = u.reasonCode();
                b.isoReasonCode = u.isoReasonCode();
                // The order keeps the hub reference of the payment: the core's debit is booked under it (#322).
                b.submission = base.withStatus(s, null, u.hubSequence(), u.statusAt());
                events.add("payments.order.returned.v2");
            }
            case RJCT -> {
                if (status == OrderStateV2.SETTLED || last == HubStatus.RJCT) {
                    return unchanged();
                }
                b.status = OrderStateV2.FAILED;
                b.hubPending = false;
                b.reasonCode = u.reasonCode() != null ? u.reasonCode() : "HUB_REJECTED";
                b.isoReasonCode = u.isoReasonCode();
                b.submission = base.withStatus(s, u.hubReference(), u.hubSequence(), u.statusAt());
                events.add("payments.order.failed.v2");
            }
            case ACTC -> {
                if (lastRank >= s.rank() || status == OrderStateV2.SETTLED) {
                    return unchanged();
                }
                b.submission = base.withStatus(s, u.hubReference(), u.hubSequence(), u.statusAt());
                return new Change(b.build(), status, List.of());
            }
            case ACCP, PDNG -> {
                if (status == OrderStateV2.SETTLED || lastRank > s.rank()) {
                    return unchanged();
                }
                if (lastRank == s.rank() && !newer(u)) {
                    return unchanged();
                }
                boolean pending = s == HubStatus.PDNG;
                b.submission = base.withStatus(s, u.hubReference(), u.hubSequence(), u.statusAt());
                b.hubPending = pending;
                if (status == OrderStateV2.AUTHORISED || status == OrderStateV2.UNKNOWN) {
                    b.status = OrderStateV2.ROUTED;
                    events.add("payments.order.routed.v2");
                    if (pending) {
                        events.add("payments.order.hub-pending.v2");
                    }
                } else if (status == OrderStateV2.ROUTED && pending != hubPending) {
                    events.add(pending ? "payments.order.hub-pending.v2" : "payments.order.hub-resumed.v2");
                } else if (status == OrderStateV2.ROUTED) {
                    return new Change(b.build(), status, List.of());
                } else {
                    return unchanged();
                }
            }
            case ACSP -> {
                if (status == OrderStateV2.SETTLED || lastRank >= s.rank()) {
                    return unchanged();
                }
                b.status = OrderStateV2.SENT;
                b.hubPending = false;
                b.submission = base.withStatus(s, u.hubReference(), u.hubSequence(), u.statusAt());
                events.add("payments.order.sent.v2");
            }
            case ACSC -> {
                if (status == OrderStateV2.SETTLED || lastRank >= s.rank()) {
                    return unchanged();
                }
                b.status = OrderStateV2.SETTLED;
                b.hubPending = false;
                b.settledAt = u.statusAt() != null ? u.statusAt() : now;
                b.submission = base.withStatus(s, u.hubReference(), u.hubSequence(), u.statusAt());
                events.add("payments.order.settled.v2");
            }
            default -> {
                return unchanged();
            }
        }
        return new Change(b.build(), status, List.copyOf(events));
    }

    /**
     * A "not found" answer. Final only when the hub ACL says so, or when it never saw the submission and the order's own
     * {@code validUntil} plus the grace has passed (D-083); otherwise nothing changes.
     */
    public Change notFound(boolean declaredFinal, boolean submissionSeen, java.time.Duration grace, Instant now) {
        if (!status.acceptsHubStatus() || status == OrderStateV2.SETTLED) {
            return unchanged();
        }
        boolean ownDeadlinePassed = submission != null && submission.validUntil() != null
                && !now.isBefore(submission.validUntil().plus(grace));
        if (!(declaredFinal || (!submissionSeen && ownDeadlinePassed))) {
            return unchanged();
        }
        Builder b = to(OrderStateV2.FAILED, now);
        b.reasonCode = NOT_RECEIVED_BY_HUB;
        b.hubPending = false;
        b.submission = submission == null ? null : submission.withStatus(HubStatus.NOT_FOUND, null, null, now);
        return b.change(this, "payments.order.failed.v2");
    }

    /** No hub status was found by the profile's queries. Not while the hub reports the order pending. */
    public Change statusUnknown(Instant now) {
        if (hubPending) {
            throw new IllegalTransition("order " + paymentId + " is pending at the hub and cannot be marked unknown");
        }
        if (status == OrderStateV2.AUTHORISED && (submission == null || submission.state() == SubmissionV2.State.ACKNOWLEDGED
                && submission.hubStatus() != null)) {
            throw new IllegalTransition("order " + paymentId + " has no unconfirmed submission");
        }
        return to(OrderStateV2.UNKNOWN, now).change(this, "payments.order.status-unknown.v2");
    }

    /** Four-eyes repair of an UNKNOWN order with hub evidence. */
    public Change resolved(boolean settled, String reason, Instant now) {
        if (status != OrderStateV2.UNKNOWN) {
            throw new IllegalTransition("order " + paymentId + " is " + status + "; only an UNKNOWN order is resolved by repair");
        }
        Builder b = to(settled ? OrderStateV2.SETTLED : OrderStateV2.FAILED, now);
        if (settled) {
            b.settledAt = now;
            return b.change(this, "payments.order.settled.v2");
        }
        b.reasonCode = reason;
        return b.change(this, "payments.order.failed.v2");
    }

    /**
     * Four-eyes repair gives up an order the hub never took (#328): FAILED with the repair's reason, so the reservation and any channel
     * hold go back. Never a resubmission (D-082). Only a state that is waiting on the hub can be released.
     */
    public Change releasedByRepair(String reason, Instant now) {
        if (status != OrderStateV2.UNKNOWN && status != OrderStateV2.AUTHORISED && status != OrderStateV2.ROUTED && status != OrderStateV2.SENT) {
            throw new IllegalTransition("order " + paymentId + " is " + status + "; repair releases only an order waiting on the hub");
        }
        Builder b = to(OrderStateV2.FAILED, now);
        b.reasonCode = reason;
        b.hubPending = false;
        return b.change(this, "payments.order.failed.v2");
    }

    public PaymentOrderV2 holdReleased(Instant now) {
        Builder b = new Builder(this);
        b.holdReleased = true;
        b.updatedAt = now;
        return b.build();
    }

    /** The channel hold must be released: the order failed or ended, or the hub accepted it and cannot consume the hold. */
    public boolean holdNeedsRelease() {
        if (holdReference == null || holdReleased) {
            return false;
        }
        if (status == OrderStateV2.FAILED || status == OrderStateV2.REJECTED || status == OrderStateV2.EXPIRED
                || status == OrderStateV2.BLOCKED) {
            return true;
        }
        HubStatus hub = submission == null ? null : submission.hubStatus();
        boolean accepted = hub == HubStatus.ACCP || hub == HubStatus.ACSP || hub == HubStatus.ACSC;
        return accepted && Boolean.FALSE.equals(holdConsumedByHub);
    }

    private boolean newer(HubUpdate u) {
        if (u.hubSequence() != null && submission.hubSequence() != null) {
            return u.hubSequence() > submission.hubSequence();
        }
        return u.statusAt() == null || submission.statusAt() == null || !u.statusAt().isBefore(submission.statusAt());
    }

    private Change unchanged() {
        return new Change(this, status, List.of());
    }

    private Builder to(OrderStateV2 target, Instant now) {
        if (!status.canMoveTo(target)) {
            throw new IllegalTransition("order " + paymentId + " cannot move from " + status + " to " + target);
        }
        Builder b = new Builder(this);
        b.status = target;
        b.updatedAt = now;
        return b;
    }

    /** Copy-and-change helper; keeps the transitions above readable. */
    private static final class Builder {
        private final PaymentOrderV2 o;
        Money amount;
        OrderStateV2 status;
        boolean hubPending;
        String limitReservationId;
        String holdReference;
        Boolean holdConsumedByHub;
        boolean holdReleased;
        SubmissionV2 submission;
        String reasonCode;
        String reasonMessage;
        String isoReasonCode;
        String creditorDisplayName;
        String authorisationRef;
        String authMethod;
        Instant signedAt;
        Instant updatedAt;
        Instant authorisedAt;
        Instant settledAt;

        Builder(PaymentOrderV2 o) {
            this.o = o;
            amount = o.amount;
            status = o.status;
            hubPending = o.hubPending;
            limitReservationId = o.limitReservationId;
            holdReference = o.holdReference;
            holdConsumedByHub = o.holdConsumedByHub;
            holdReleased = o.holdReleased;
            submission = o.submission;
            reasonCode = o.reasonCode;
            reasonMessage = o.reasonMessage;
            isoReasonCode = o.isoReasonCode;
            creditorDisplayName = o.creditorDisplayName;
            authorisationRef = o.authorisationRef;
            authMethod = o.authMethod;
            signedAt = o.signedAt;
            updatedAt = o.updatedAt;
            authorisedAt = o.authorisedAt;
            settledAt = o.settledAt;
        }

        PaymentOrderV2 build() {
            return new PaymentOrderV2(o.tenantId, o.paymentId, o.paymentType, o.partyId, o.payeeId, o.debtorAccountId, amount,
                    o.creditor, o.remittance, o.creditorReference, o.uetr, o.endToEndId, o.requestedExecutionDate, o.businessDate,
                    status, hubPending, limitReservationId, holdReference, holdConsumedByHub, holdReleased, submission, reasonCode,
                    reasonMessage, isoReasonCode, creditorDisplayName, authorisationRef, authMethod, signedAt, o.createdAt,
                    updatedAt, authorisedAt, settledAt);
        }

        Change change(PaymentOrderV2 before, String event) {
            return new Change(build(), before.status, List.of(event));
        }
    }
}
