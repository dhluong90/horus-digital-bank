-- #294: customers add, rename and delete their own payees, and the first payment to a payee is remembered per payee.
-- Additive columns on cus_payee; rollback is DROP INDEX cus_payee_target, DROP TABLE cus_payee_audit and dropping the three columns.
ALTER TABLE cus_payee
    ADD COLUMN first_paid_at timestamptz,
    ADD COLUMN target_key    text,
    ADD COLUMN updated_at    timestamptz;

-- One saved payee per destination per customer ("bankCode:account" or "PROXYTYPE:value"), so a duplicate add is a 409, not a second row.
CREATE UNIQUE INDEX cus_payee_target ON cus_payee (tenant_id, party_id, target_key) WHERE target_key IS NOT NULL;

-- Append-only: who changed which payee, how, and which step-up approved it. No token, no proof, no account number.
CREATE TABLE cus_payee_audit (
    tenant_id         text        NOT NULL,
    audit_id          text        NOT NULL,
    payee_id          text        NOT NULL,
    party_id          text        NOT NULL,
    action            text        NOT NULL CHECK (action IN ('ADDED', 'RENAMED', 'DELETED', 'FIRST_PAYMENT_RECORDED')),
    detail            text,
    authorisation_ref text,
    auth_method       text,
    actor             text,
    correlation_id    text,
    occurred_at       timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX cus_payee_audit_payee ON cus_payee_audit (tenant_id, payee_id, occurred_at);

CREATE FUNCTION cus_payee_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'cus_payee_audit is append-only';
END;
$$;
CREATE TRIGGER cus_payee_audit_no_change BEFORE UPDATE OR DELETE ON cus_payee_audit
    FOR EACH ROW EXECUTE FUNCTION cus_payee_audit_immutable();
