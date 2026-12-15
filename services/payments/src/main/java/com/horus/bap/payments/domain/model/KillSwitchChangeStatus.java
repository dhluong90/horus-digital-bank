package com.horus.bap.payments.domain.model;

/** Where a proposed kill-switch change stands: it applies only once APPROVED. */
public enum KillSwitchChangeStatus {
    PENDING_APPROVAL,
    APPROVED,
    REJECTED
}
