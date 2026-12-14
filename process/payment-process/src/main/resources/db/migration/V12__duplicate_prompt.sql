-- #303: the repeat warning a payment waits on, and what the customer is shown of their own earlier payment (payee masked as D-099 says,
-- amount, time). WAITING until the customer answers or the time to answer passes; then CONFIRMED, DECLINED or EXPIRED.
-- The row never holds the window, a rule row or any threshold. Retention: every insert deletes rows older than
-- payment-process.duplicate.prompt-retention (default 90 days), as the vault tables do. Additive: rollback is DROP TABLE prc_duplicate_audit, prc_duplicate_prompt.
CREATE TABLE prc_duplicate_prompt (
    tenant_id          text        NOT NULL,
    payment_id         text        NOT NULL,
    earlier_payment_id text        NOT NULL,
    payee_name_masked  text        NOT NULL,
    amount_minor       bigint      NOT NULL CHECK (amount_minor > 0),
    currency           char(3)     NOT NULL,
    earlier_created_at timestamptz NOT NULL,
    state              text        NOT NULL CHECK (state IN ('WAITING', 'CONFIRMED', 'DECLINED', 'EXPIRED')),
    created_at         timestamptz NOT NULL,
    answered_at        timestamptz,
    PRIMARY KEY (tenant_id, payment_id)
);
CREATE INDEX prc_duplicate_prompt_created ON prc_duplicate_prompt (created_at);

-- Immutable audit of the warning (who, what, when, tenant): PROMPTED, CONFIRMED, DECLINED, EXPIRED. Written in the same statement as the
-- change of prc_duplicate_prompt, never updated or deleted, and kept after the prompt row is purged. The actor is the customer of the
-- token for CONFIRMED and DECLINED, and a system name otherwise.
CREATE TABLE prc_duplicate_audit (
    id                 bigserial   PRIMARY KEY,
    tenant_id          text        NOT NULL,
    payment_id         text        NOT NULL,
    event              text        NOT NULL CHECK (event IN ('PROMPTED', 'CONFIRMED', 'DECLINED', 'EXPIRED')),
    actor              text        NOT NULL,
    earlier_payment_id text,
    occurred_at        timestamptz NOT NULL
);
CREATE INDEX prc_duplicate_audit_payment ON prc_duplicate_audit (tenant_id, payment_id, occurred_at);
CREATE FUNCTION prc_duplicate_audit_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'prc_duplicate_audit is append-only';
END $$;
CREATE TRIGGER prc_duplicate_audit_no_change BEFORE UPDATE OR DELETE ON prc_duplicate_audit
    FOR EACH ROW EXECUTE FUNCTION prc_duplicate_audit_append_only();

-- TRUNCATE skips row triggers, so it is blocked by a statement trigger of its own.
CREATE TRIGGER prc_duplicate_audit_no_truncate BEFORE TRUNCATE ON prc_duplicate_audit
    FOR EACH STATEMENT EXECUTE FUNCTION prc_duplicate_audit_append_only();
