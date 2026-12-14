-- Bank caps per payment type and channel (#299). A cap changes only through a proposal that a second operator approves.

CREATE TABLE pay_bank_limit_change (
    tenant_id         text        NOT NULL,
    change_id         text        NOT NULL,
    limit_type        text        NOT NULL,
    channel           text        NOT NULL DEFAULT 'ALL',
    currency          char(3)     NOT NULL,
    daily_minor       bigint      NOT NULL CHECK (daily_minor > 0),
    per_payment_minor bigint      NOT NULL CHECK (per_payment_minor > 0 AND per_payment_minor <= daily_minor),
    status            text        NOT NULL CHECK (status IN ('PENDING_APPROVAL', 'APPROVED', 'REJECTED')),
    reason            text        NOT NULL,
    proposed_by       text        NOT NULL,
    proposed_at       timestamptz NOT NULL,
    decided_by        text,
    decided_at        timestamptz,
    decision_reason   text,
    version           bigint      NOT NULL DEFAULT 1,
    PRIMARY KEY (tenant_id, change_id)
);

CREATE INDEX pay_bank_limit_change_status_idx
    ON pay_bank_limit_change (tenant_id, status, proposed_at DESC, change_id DESC);

-- The approved caps in force: one row per payment type and channel, written only when a change is approved.
CREATE TABLE pay_bank_limit_cap (
    tenant_id         text        NOT NULL,
    limit_type        text        NOT NULL,
    channel           text        NOT NULL,
    currency          char(3)     NOT NULL,
    daily_minor       bigint      NOT NULL CHECK (daily_minor > 0),
    per_payment_minor bigint      NOT NULL CHECK (per_payment_minor > 0),
    change_id         text        NOT NULL,
    approved_by       text        NOT NULL,
    approved_at       timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, limit_type, channel)
);

ALTER TABLE pay_control_audit DROP CONSTRAINT pay_control_audit_control_kind_check;
ALTER TABLE pay_control_audit ADD CONSTRAINT pay_control_audit_control_kind_check
    CHECK (control_kind IN ('KILL_SWITCH', 'OPERATOR_BLOCK', 'BANK_LIMIT_CAP'));

-- The audit trail is append-only: no update, no delete.
CREATE FUNCTION pay_control_audit_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'pay_control_audit is append-only';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER pay_control_audit_no_change
    BEFORE UPDATE OR DELETE ON pay_control_audit
    FOR EACH ROW EXECUTE FUNCTION pay_control_audit_append_only();
