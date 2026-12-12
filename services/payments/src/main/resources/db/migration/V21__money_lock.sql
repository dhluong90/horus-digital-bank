-- #306: Money Lock, a customer's voluntary lock on part of their own money, held as a lien in the core through core-acl (D-102).
-- pay_money_lock is the state; pay_money_lock_audit is the append-only trail of every state change, with the iam proof of an unlock.
-- Additive tables. Rollback: DROP TABLE pay_money_lock_audit, pay_money_lock (nothing else depends on them); a lien already placed in
-- the core then has to be released there by the bank's own process.
CREATE TABLE pay_money_lock (
    tenant_id           text        NOT NULL,
    lock_id             text        NOT NULL,
    party_id            text        NOT NULL,
    account_id          text        NOT NULL,
    currency            char(3)     NOT NULL,
    amount_minor        bigint      NOT NULL CHECK (amount_minor > 0),
    status              text        NOT NULL CHECK (status IN ('PLACING', 'LOCKED', 'UNLOCKING', 'RELEASED')),
    core_lien_id        text,
    locked_at           timestamptz NOT NULL,
    unlock_requested_at timestamptz,
    unlock_at           timestamptz,
    unlock_auth_ref     text,
    unlock_auth_method  text,
    released_at         timestamptz,
    claim_until         timestamptz,
    PRIMARY KEY (tenant_id, lock_id),
    CHECK (status <> 'UNLOCKING' OR (unlock_at IS NOT NULL AND unlock_auth_ref IS NOT NULL AND unlock_auth_method IS NOT NULL))
);

-- One lock that is not released per account.
CREATE UNIQUE INDEX pay_money_lock_open_account ON pay_money_lock (tenant_id, account_id) WHERE status <> 'RELEASED';
CREATE INDEX pay_money_lock_party ON pay_money_lock (tenant_id, party_id, status);
CREATE INDEX pay_money_lock_due ON pay_money_lock (unlock_at) WHERE status = 'UNLOCKING';

CREATE TABLE pay_money_lock_audit (
    audit_id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id         text        NOT NULL,
    lock_id           text        NOT NULL,
    action            text        NOT NULL,
    actor             text        NOT NULL,
    authorisation_ref text,
    auth_method       text,
    detail            text,
    at                timestamptz NOT NULL
);

CREATE INDEX pay_money_lock_audit_lock ON pay_money_lock_audit (tenant_id, lock_id, audit_id);

CREATE FUNCTION pay_money_lock_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_money_lock_audit is append-only';
END $$;

CREATE TRIGGER pay_money_lock_audit_no_change BEFORE UPDATE OR DELETE ON pay_money_lock_audit
    FOR EACH ROW EXECUTE FUNCTION pay_money_lock_audit_immutable();

-- TRUNCATE skips row triggers, so it is blocked by a statement trigger of its own.
CREATE TRIGGER pay_money_lock_audit_no_truncate BEFORE TRUNCATE ON pay_money_lock_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_money_lock_audit_immutable();
