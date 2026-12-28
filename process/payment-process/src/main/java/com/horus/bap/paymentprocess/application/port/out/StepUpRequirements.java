package com.horus.bap.paymentprocess.application.port.out;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** What the customer is asked for while a payment waits in PENDING_AUTH, as the {@code pay-step-up} rule set decided (#301). */
public interface StepUpRequirements {

    /** Step-up or signing, with the generic reason code the app maps to one line. Never carries a threshold or a rule row. */
    record Requirement(String kind, String reasonCode) {
        public static final String STEP_UP = "STEP_UP";
        public static final String SIGNING = "SIGNING";
        /** The rule asked nothing when a payment for a later date was made (D-122). */
        public static final String NONE = "NONE";
    }

    /** How a wait ended: the customer confirmed, the time passed with nothing sent, or it ended for another reason. */
    enum End { CONFIRMED, NOT_CONFIRMED, ENDED }

    /**
     * One payment of the customer's list (#716).
     *
     * @param confirmBy the time by which the customer must confirm, or the time that passed
     * @param waiting   whether the customer can still confirm it
     */
    record ToConfirm(String paymentId, Instant confirmBy, boolean waiting) {
    }

    /**
     * Stores what the customer is asked for and until when. A repeat for the same payment (a retried step) never moves the time.
     *
     * @return the time that holds: the one of the first call
     */
    Instant open(String tenantId, String paymentId, Requirement requirement, Instant confirmBy);

    /** Ends the wait; only the first end counts. */
    void close(String tenantId, String paymentId, End end);

    /** The time by which a payment must be confirmed; empty when none was kept. */
    Optional<Instant> confirmBy(String tenantId, String paymentId);

    /**
     * The customer's own payments that wait for them, soonest end first, then those not confirmed since {@code notConfirmedSince}, newest
     * first; at most {@code limit} of each.
     */
    List<ToConfirm> findToConfirm(String tenantId, String customerId, Instant now, Instant notConfirmedSince, int limit);

    /** Notes that the rule asked nothing of a payment for a later date; an answer already kept stays. */
    void notNeeded(String tenantId, String paymentId);

    Optional<Requirement> find(String tenantId, String paymentId);
}
