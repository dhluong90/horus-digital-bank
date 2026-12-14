-- #300: a customer's own daily limit per payment type. It sits on top of the bank's caps and the rule set and can only lower them:
-- the payment check takes the lowest of the three. A raise does not change daily_minor; it is held in the pending_* columns until its
-- wait (D-104) has elapsed by the database clock, and the apply job (or the next write for the row) then makes it the limit.
-- pay_customer_limit_audit is the append-only trail, with the iam proof of a raise.
-- Additive tables. Rollback: DROP TABLE pay_customer_limit_audit, pay_customer_limit (nothing else depends on them); customers then
-- fall back to the bank's caps and the rule set.
CREATE TABLE pay_customer_limit (
    tenant_id             text        NOT NULL,
    party_id              text        NOT NULL,
    limit_type            text        NOT NULL,
    currency              char(3)     NOT NULL,
    daily_minor           bigint      NOT NULL CHECK (daily_minor > 0),
    pending_daily_minor   bigint      CHECK (pending_daily_minor > 0),
    pending_requested_at  timestamptz,
    pending_effective_at  timestamptz,
    pending_auth_ref      text,
    pending_auth_method   text,
    version               bigint      NOT NULL DEFAULT 1,
    updated_at            timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, party_id, limit_type),
    CHECK ((pending_daily_minor IS NULL) = (pending_effective_at IS NULL)
       AND (pending_daily_minor IS NULL) = (pending_auth_ref IS NULL)
       AND (pending_daily_minor IS NULL) = (pending_requested_at IS NULL)),
    CHECK (pending_daily_minor IS NULL OR pending_daily_minor > daily_minor)
);

CREATE INDEX pay_customer_limit_due ON pay_customer_limit (pending_effective_at) WHERE pending_daily_minor IS NOT NULL;

CREATE TABLE pay_customer_limit_audit (
    audit_id          bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id         text        NOT NULL,
    party_id          text        NOT NULL,
    limit_type        text        NOT NULL,
    action            text        NOT NULL,
    actor             text        NOT NULL,
    currency          char(3)     NOT NULL,
    previous_minor    bigint,
    new_minor         bigint      NOT NULL,
    effective_at      timestamptz,
    authorisation_ref text,
    auth_method       text,
    at                timestamptz NOT NULL
);

CREATE INDEX pay_customer_limit_audit_party ON pay_customer_limit_audit (tenant_id, party_id, limit_type, audit_id);

CREATE FUNCTION pay_customer_limit_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_customer_limit_audit is append-only';
END $$;

CREATE TRIGGER pay_customer_limit_audit_no_change BEFORE UPDATE OR DELETE ON pay_customer_limit_audit
    FOR EACH ROW EXECUTE FUNCTION pay_customer_limit_audit_immutable();

-- TRUNCATE skips row triggers, so it is blocked by a statement trigger of its own.
CREATE TRIGGER pay_customer_limit_audit_no_truncate BEFORE TRUNCATE ON pay_customer_limit_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_customer_limit_audit_immutable();
