-- #311, #312: scheduled and recurring payments. A standing instruction is the plan; each occurrence is an ordinary order that the
-- Process layer makes on the day, linked here. The audit table is append-only. Additive tables only.
-- Rollback: DROP TABLE pay_standing_instruction_order, pay_standing_instruction_audit, pay_standing_instruction (nothing else depends on them).
CREATE TABLE pay_standing_instruction (
    tenant_id          text        NOT NULL,
    instruction_id     text        NOT NULL,
    party_id           text        NOT NULL,
    payment_type       text        NOT NULL,
    debtor_account_id  text        NOT NULL,
    currency           char(3)     NOT NULL,
    amount_minor       bigint      NOT NULL CHECK (amount_minor > 0),
    creditor           jsonb       NOT NULL,
    remittance_info    text,
    creditor_reference text,
    frequency          text        NOT NULL CHECK (frequency IN ('DAILY', 'WEEKLY', 'MONTHLY', 'YEARLY')),
    interval_n         integer     NOT NULL CHECK (interval_n BETWEEN 1 AND 12),
    count_limit        integer     CHECK (count_limit BETWEEN 1 AND 999),
    end_date           date,
    business_day_rule  text        NOT NULL CHECK (business_day_rule IN ('FOLLOWING', 'PRECEDING', 'MODIFIED_FOLLOWING')),
    first_date         date        NOT NULL,
    status             text        NOT NULL CHECK (status IN ('ACTIVE', 'STOPPED', 'COMPLETED')),
    next_occurrence    integer     NOT NULL,
    next_run           date,
    created_at         timestamptz NOT NULL,
    updated_at         timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, instruction_id)
);
CREATE INDEX pay_standing_instruction_party ON pay_standing_instruction (tenant_id, party_id, created_at DESC);
CREATE INDEX pay_standing_instruction_due ON pay_standing_instruction (next_run) WHERE status = 'ACTIVE';

-- One order per occurrence of a plan; the unique key is what stops a repeated occurrence event from making a second payment.
CREATE TABLE pay_standing_instruction_order (
    tenant_id      text        NOT NULL,
    instruction_id text        NOT NULL,
    occurrence     integer     NOT NULL CHECK (occurrence >= 1),
    payment_id     text        NOT NULL,
    linked_at      timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, instruction_id, occurrence),
    UNIQUE (tenant_id, payment_id),
    FOREIGN KEY (tenant_id, instruction_id) REFERENCES pay_standing_instruction (tenant_id, instruction_id)
);

CREATE TABLE pay_standing_instruction_audit (
    tenant_id      text        NOT NULL,
    audit_id       text        NOT NULL,
    instruction_id text        NOT NULL,
    action         text        NOT NULL,
    actor          text        NOT NULL,
    detail         text,
    at             timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);

CREATE FUNCTION pay_standing_instruction_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_standing_instruction_audit is append-only';
END $$;

CREATE TRIGGER pay_standing_instruction_audit_no_change BEFORE UPDATE OR DELETE ON pay_standing_instruction_audit
    FOR EACH ROW EXECUTE FUNCTION pay_standing_instruction_audit_immutable();
CREATE TRIGGER pay_standing_instruction_audit_no_truncate BEFORE TRUNCATE ON pay_standing_instruction_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_standing_instruction_audit_immutable();
