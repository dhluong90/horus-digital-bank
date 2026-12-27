package com.horus.bap.payments.domain.model;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/**
 * One proposed decision on a payment held for a check (D-148, D-149). A maker proposes with a reason, a different person approves or turns
 * it down. It lapses when the payment leaves the held state first. The end of the hold is fixed when the hold begins and never moves.
 */
public record HeldPaymentDecision(String tenantId, String decisionId, String paymentId, Outcome outcome, Status status, String reason,
                                  Person proposedBy, Set<String> proposedByLinked, Instant proposedAt, Person decidedBy, Instant decidedAt, String decisionReason,
                                  Instant heldAt, Instant holdEndsAt, long version) {

    public enum Outcome { RELEASE, REFUSE }

    public enum Status { PENDING_APPROVAL, APPROVED, REJECTED, LAPSED }

    public HeldPaymentDecision {
        proposedByLinked = proposedByLinked == null ? Set.of() : Set.copyOf(proposedByLinked);
    }

    /** The operator's token subject and the name colleagues see. */
    public record Person(String id, String name) {
    }

    /** The time a payment is held for: from the moment it was held, up to but not including the end. */
    public record Hold(Instant heldAt, Instant endsAt) {
        public boolean endedAt(Instant now) {
            return !now.isBefore(endsAt);
        }
    }

    public static HeldPaymentDecision propose(String tenantId, String decisionId, String paymentId, Outcome outcome, String reason,
                                              Person maker, Set<String> makerLinked, Hold hold, Instant now) {
        return new HeldPaymentDecision(tenantId, decisionId, paymentId, outcome, Status.PENDING_APPROVAL, reason, maker, makerLinked, now, null, null, null,
                hold.heldAt(), hold.endsAt(), 1);
    }

    public HeldPaymentDecision approved(Person checker, Instant now) {
        return ended(Status.APPROVED, checker, null, now);
    }

    public HeldPaymentDecision rejected(Person checker, String why, Instant now) {
        return ended(Status.REJECTED, checker, why, now);
    }

    /** The payment moved before a second person decided. Nobody decided, so no person is named. */
    public HeldPaymentDecision lapsed(Instant now) {
        return ended(Status.LAPSED, null, null, now);
    }

    /** True when the person holds a customer id the proposer also holds: two logins of one customer are not two people. */
    public boolean sharesACustomerWith(Set<String> linked) {
        return linked != null && linked.stream().anyMatch(proposedByLinked::contains);
    }

    public boolean isPending() {
        return status == Status.PENDING_APPROVAL;
    }

    public Hold hold() {
        return new Hold(heldAt, holdEndsAt);
    }

    /** Whole seconds until the hold ends, never below 0; null once the proposal no longer waits. */
    public Long secondsLeft(Instant now) {
        return isPending() ? Math.max(0, Duration.between(now, holdEndsAt).toSeconds()) : null;
    }

    private HeldPaymentDecision ended(Status to, Person by, String why, Instant now) {
        if (!isPending()) {
            throw new IllegalStateException("decision " + decisionId + " is already " + status);
        }
        if (by != null && by.id().equals(proposedBy.id())) {
            throw new IllegalStateException("decision " + decisionId + " needs a second person");
        }
        return new HeldPaymentDecision(tenantId, decisionId, paymentId, outcome, to, reason, proposedBy, proposedByLinked, proposedAt, by, now, why, heldAt,
                holdEndsAt, version + 1);
    }
}
