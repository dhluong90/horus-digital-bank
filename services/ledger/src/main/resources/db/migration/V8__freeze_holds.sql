ALTER TABLE led_hold
    ADD COLUMN hold_type text NOT NULL DEFAULT 'PAYMENT' CHECK (hold_type IN ('PAYMENT', 'FREEZE')),
    ADD COLUMN freeze_reason text,
    ADD COLUMN reviewed_by text,
    ADD COLUMN reviewed_at timestamptz;

CREATE INDEX led_hold_type_idx ON led_hold (tenant_id, hold_type, status);

CREATE TABLE led_hold_audit (
    tenant_id   text        NOT NULL,
    audit_id    text        NOT NULL,
    hold_id     text        NOT NULL,
    hold_type   text        NOT NULL CHECK (hold_type IN ('PAYMENT', 'FREEZE')),
    action      text        NOT NULL,
    actor       text        NOT NULL,
    reason      text,
    occurred_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id),
    FOREIGN KEY (tenant_id, hold_id) REFERENCES led_hold (tenant_id, hold_id)
);

CREATE INDEX led_hold_audit_hold_idx ON led_hold_audit (tenant_id, hold_id, occurred_at ASC, audit_id ASC);
