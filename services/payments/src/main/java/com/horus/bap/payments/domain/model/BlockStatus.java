package com.horus.bap.payments.domain.model;

/** Lifecycle state of an operator-imposed payment block (W19, D-065). */
public enum BlockStatus {
    PENDING_APPROVAL,
    APPROVED,
    LAPSED,
    LIFTED
}
