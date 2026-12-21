-- M5 search and trace (#329, D-128). Additive. Rollback: DROP TABLE pay_ops_audit, pay_rule_decision; DROP INDEX pay_outbox_key, pay_order_tenant_created,
-- pay_order_e2e, pay_order_hub_reference, pay_order_uetr, pay_order_amount.

-- A rule decision on one payment, with the rule set and its version, as the process that took it reported it (the trace shows which
-- version decided). It holds no customer name and no account number: only what the decision needs an auditor to read.
CREATE TABLE pay_rule_decision (
    tenant_id       text        NOT NULL,
    decision_id     text        NOT NULL,
    payment_id      text        NOT NULL,
    decision_key    text        NOT NULL,
    stage           text        NOT NULL,
    rule_set        text        NOT NULL,
    rule_set_version integer    NOT NULL CHECK (rule_set_version > 0),
    rule_id         text,
    outcome         text        NOT NULL,
    summary         text,
    published_at    timestamptz,
    decided_at      timestamptz NOT NULL,
    recorded_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, decision_id),
    UNIQUE (tenant_id, payment_id, decision_key)
);
CREATE INDEX pay_rule_decision_payment ON pay_rule_decision (tenant_id, payment_id, decided_at, decision_id);

-- Who opened a payment's trace and who exported its evidence, with their role, the reason and the file's fingerprint (D-128).
CREATE TABLE pay_ops_audit (
    tenant_id   text        NOT NULL,
    audit_id    text        NOT NULL,
    action      text        NOT NULL CHECK (action IN ('OPENED_TRACE', 'EXPORTED_EVIDENCE')),
    payment_id  text        NOT NULL,
    actor       text        NOT NULL,
    actor_name  text        NOT NULL,
    actor_role  text        NOT NULL,
    reason      text,
    unmasked    boolean     NOT NULL DEFAULT false,
    fingerprint text,
    at          timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX pay_ops_audit_payment ON pay_ops_audit (tenant_id, payment_id, at, audit_id);

CREATE FUNCTION pay_ops_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_ops_audit is append-only';
END $$;

CREATE TRIGGER pay_ops_audit_no_change BEFORE UPDATE OR DELETE ON pay_ops_audit
    FOR EACH ROW EXECUTE FUNCTION pay_ops_audit_immutable();
CREATE TRIGGER pay_ops_audit_no_truncate BEFORE TRUNCATE ON pay_ops_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_ops_audit_immutable();

-- Search by date, by reference and by amount, newest first, every one led by the tenant.
CREATE INDEX pay_order_tenant_created ON pay_order (tenant_id, created_at DESC, payment_id DESC);
CREATE INDEX pay_order_e2e ON pay_order (tenant_id, end_to_end_id) WHERE end_to_end_id IS NOT NULL;
CREATE INDEX pay_order_hub_reference ON pay_order (tenant_id, hub_reference) WHERE hub_reference IS NOT NULL;
CREATE INDEX pay_order_uetr ON pay_order (tenant_id, uetr);
CREATE INDEX pay_order_amount ON pay_order (tenant_id, currency, amount_minor, created_at DESC);

-- The trace reads the outbox by tenant and event key (the payment id); without this every trace and export scans the whole table.
CREATE INDEX pay_outbox_key ON pay_outbox (tenant_id, event_key, seq);
