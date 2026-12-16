package com.horus.bap.payments.domain.model;

/** Kind of payment control subject recorded in control audit entries. */
public enum ControlKind {
    KILL_SWITCH,
    OPERATOR_BLOCK,
    BANK_LIMIT_CAP,
    PAYMENT_TYPE_SWITCH,
    STEP_UP_SPENT_UNSIGNED
}
