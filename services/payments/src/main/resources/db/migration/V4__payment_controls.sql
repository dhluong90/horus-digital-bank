CREATE TABLE pay_payment_control (
    tenant_id             text        NOT NULL,
    party_id              text        NOT NULL,
    kill_switch           boolean     NOT NULL DEFAULT false,
    kill_switch_reason    text,
    kill_switch_at        timestamptz,
    version               bigint      NOT NULL DEFAULT 1,
    updated_at            timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, party_id)
);

CREATE TABLE pay_payment_block (
    tenant_id     text        NOT NULL,
    block_id      text        NOT NULL,
    party_id      text,
    payment_type  text,
    status        text        NOT NULL CHECK (status IN ('PENDING_APPROVAL', 'APPROVED', 'LAPSED', 'LIFTED')),
    reason        text        NOT NULL,
    created_by    text        NOT NULL,
    created_at    timestamptz NOT NULL,
    expires_at    timestamptz NOT NULL,
    approved_by   text,
    approved_at   timestamptz,
    lifted_by     text,
    lifted_at     timestamptz,
    lifted_reason text,
    version       bigint      NOT NULL DEFAULT 1,
    PRIMARY KEY (tenant_id, block_id)
);

CREATE INDEX pay_payment_block_active_idx
    ON pay_payment_block (tenant_id, party_id, payment_type, status, expires_at);

CREATE TABLE pay_control_audit (
    tenant_id    text        NOT NULL,
    audit_id     text        NOT NULL,
    control_kind text        NOT NULL CHECK (control_kind IN ('KILL_SWITCH', 'OPERATOR_BLOCK')),
    subject_id   text        NOT NULL,
    party_id     text,
    action       text        NOT NULL,
    actor        text        NOT NULL,
    reason       text,
    occurred_at  timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);

CREATE INDEX pay_control_audit_party_idx
    ON pay_control_audit (tenant_id, party_id, occurred_at DESC, audit_id DESC);
