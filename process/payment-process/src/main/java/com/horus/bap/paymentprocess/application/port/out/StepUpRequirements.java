package com.horus.bap.paymentprocess.application.port.out;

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

    /** Notes that the rule asked nothing of a payment for a later date; an answer already kept stays. */
    void notNeeded(String tenantId, String paymentId);

    /** Stores the requirement of a payment; a repeat for the same payment replaces it (a retried step). */
    void record(String tenantId, String paymentId, Requirement requirement);

    Optional<Requirement> find(String tenantId, String paymentId);
}
