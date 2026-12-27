-- Names on an operator block, and who looked up a customer to block (#666, D-151).
-- The staff names come from the operator's token. The customer's name is stored masked, never in full.
-- Additive. Rollback: DROP the four columns, the table and its function; no other object uses them.
ALTER TABLE pay_payment_block
    ADD COLUMN party_name_masked text,
    ADD COLUMN created_by_name   text,
    ADD COLUMN approved_by_name  text,
    ADD COLUMN lifted_by_name    text;

-- One row for each time an operator asked whose number it is, whatever the answer. It holds the number asked for and never a name.
CREATE TABLE pay_customer_lookup_audit (
    tenant_id text        NOT NULL,
    audit_id  text        NOT NULL,
    party_id  text        NOT NULL,
    actor     text        NOT NULL,
    outcome   text        NOT NULL CHECK (outcome IN ('FOUND', 'NOT_FOUND', 'UNAVAILABLE')),
    at        timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX pay_customer_lookup_audit_actor ON pay_customer_lookup_audit (tenant_id, actor, at);

CREATE FUNCTION pay_customer_lookup_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_customer_lookup_audit is append-only';
END $$;

CREATE TRIGGER pay_customer_lookup_audit_no_change BEFORE UPDATE OR DELETE ON pay_customer_lookup_audit
    FOR EACH ROW EXECUTE FUNCTION pay_customer_lookup_audit_immutable();
CREATE TRIGGER pay_customer_lookup_audit_no_truncate BEFORE TRUNCATE ON pay_customer_lookup_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_customer_lookup_audit_immutable();
