package com.horus.bap.payments.domain.model;

/** Where a proposed bank cap change stands: it applies only once APPROVED. */
public enum BankLimitChangeStatus {
    PENDING_APPROVAL,
    APPROVED,
    REJECTED
}
