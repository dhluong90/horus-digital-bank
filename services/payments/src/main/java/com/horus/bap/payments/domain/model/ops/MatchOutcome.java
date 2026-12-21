package com.horus.bap.payments.domain.model.ops;

public enum MatchOutcome {
    /** Both sides hold the order in the same status class. */
    MATCHED,
    /** Both sides hold the order and disagree, or our side does not know. */
    MISMATCH,
    /** The hub holds an order we have no record of (D-127): a money case for Payments Operations. */
    HUB_ONLY,
    /** We handed an order to the hub and its report does not list it. */
    OURS_ONLY
}
