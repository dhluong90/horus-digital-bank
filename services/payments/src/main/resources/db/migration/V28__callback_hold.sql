-- #304: a payment the scam score holds for a bank call-back (D-105). pay_callback_hold is the state; pay_callback_hold_audit is the
-- append-only trail of every hold, release, cancel and expiry with the actor. The row keeps the score and signals for the operator only;
-- no customer read returns them. The limit reservation is pinned while the hold is HELD, so the expiry sweep never frees it.
-- Additive tables. Rollback: DROP TABLE pay_callback_hold_audit, pay_callback_hold (nothing else depends on them); a reservation pinned
-- by a hold then has to be released through POST /api/v1/limit-reservations/{id}:release.
CREATE TABLE pay_callback_hold (
    tenant_id        text        NOT NULL,
    payment_id       text        NOT NULL,
    party_id         text        NOT NULL,
    reservation_id   text,
    currency         char(3)     NOT NULL,
    amount_minor     bigint      NOT NULL CHECK (amount_minor > 0),
    score            integer     NOT NULL CHECK (score BETWEEN 0 AND 100),
    signals          text        NOT NULL DEFAULT '',
    status           text        NOT NULL CHECK (status IN ('HELD', 'RELEASED', 'CANCELLED', 'EXPIRED')),
    held_at          timestamptz NOT NULL,
    call_back_by     timestamptz NOT NULL,
    hold_expires_at  timestamptz NOT NULL,
    decided_at       timestamptz,
    decided_by       text,
    decision_reason  text,
    PRIMARY KEY (tenant_id, payment_id),
    CHECK (hold_expires_at > held_at),
    CHECK (call_back_by <= hold_expires_at),
    CHECK (status = 'HELD' OR (decided_at IS NOT NULL AND decided_by IS NOT NULL))
);

CREATE INDEX pay_callback_hold_status ON pay_callback_hold (tenant_id, status, held_at, payment_id);
CREATE INDEX pay_callback_hold_due ON pay_callback_hold (hold_expires_at) WHERE status = 'HELD';

CREATE TABLE pay_callback_hold_audit (
    audit_id    bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id   text        NOT NULL,
    payment_id  text        NOT NULL,
    action      text        NOT NULL CHECK (action IN ('HELD', 'RELEASED', 'CANCELLED', 'EXPIRED')),
    actor       text        NOT NULL,
    detail      text,
    at          timestamptz NOT NULL
);

CREATE INDEX pay_callback_hold_audit_payment ON pay_callback_hold_audit (tenant_id, payment_id, audit_id);

CREATE FUNCTION pay_callback_hold_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_callback_hold_audit is append-only';
END $$;

CREATE TRIGGER pay_callback_hold_audit_no_change BEFORE UPDATE OR DELETE ON pay_callback_hold_audit
    FOR EACH ROW EXECUTE FUNCTION pay_callback_hold_audit_immutable();

-- TRUNCATE skips row triggers, so it is blocked by a statement trigger of its own.
CREATE TRIGGER pay_callback_hold_audit_no_truncate BEFORE TRUNCATE ON pay_callback_hold_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_callback_hold_audit_immutable();
