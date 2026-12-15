-- Kill switch per payment type for every customer (#305, D-101). A switch changes only through a proposal that a second
-- operator approves. The change table is the history; the in-force table is what the next order reads.

CREATE TABLE pay_kill_switch_change (
    tenant_id       text        NOT NULL,
    change_id       text        NOT NULL,
    payment_type    text        NOT NULL,
    switch_off      boolean     NOT NULL,
    status          text        NOT NULL CHECK (status IN ('PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
    reason          text        NOT NULL,
    proposed_by     text        NOT NULL,
    proposed_at     timestamptz NOT NULL,
    decided_by      text,
    decided_at      timestamptz,
    decision_reason text,
    version         bigint      NOT NULL DEFAULT 1,
    PRIMARY KEY (tenant_id, change_id),
    CHECK (decided_by IS NULL OR decided_by <> proposed_by)
);

CREATE INDEX pay_kill_switch_change_status_idx
    ON pay_kill_switch_change (tenant_id, status, proposed_at DESC, change_id DESC);

-- One row per payment type that was ever switched; switch_off true means new orders of the type are refused.
CREATE TABLE pay_kill_switch (
    tenant_id    text        NOT NULL,
    payment_type text        NOT NULL,
    switch_off   boolean     NOT NULL,
    reason       text        NOT NULL,
    change_id    text        NOT NULL,
    proposed_by  text        NOT NULL,
    approved_by  text        NOT NULL,
    approved_at  timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, payment_type)
);

ALTER TABLE pay_control_audit DROP CONSTRAINT pay_control_audit_control_kind_check;
ALTER TABLE pay_control_audit ADD CONSTRAINT pay_control_audit_control_kind_check
    CHECK (control_kind IN ('KILL_SWITCH', 'OPERATOR_BLOCK', 'BANK_LIMIT_CAP', 'PAYMENT_TYPE_SWITCH'));

-- TRUNCATE skips row triggers, so the audit trail gets a statement trigger of its own (as pay_money_lock_audit in V21).
CREATE TRIGGER pay_control_audit_no_truncate
    BEFORE TRUNCATE ON pay_control_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_control_audit_append_only();
