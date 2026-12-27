-- Two people decide a payment held for a check (#676, D-148, D-149). Additive tables only, so replicas on the previous release keep working.
-- Rollback: DROP TABLE pay_held_payment_audit, pay_held_payment_decision, pay_held_payment; DROP FUNCTION pay_held_payment_audit_immutable().
-- Export the audit first. A decision already approved has moved its order, which a drop does not undo.

-- When the hold of a payment began and ends. The end is fixed here, so a later change of the setting does not move it. A payment held before
-- this release has no row; the service then counts from the order's last change.
CREATE TABLE pay_held_payment (
    tenant_id  text        NOT NULL,
    payment_id text        NOT NULL,
    held_at    timestamptz NOT NULL,
    ends_at    timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, payment_id),
    CHECK (ends_at > held_at)
);

-- One row per proposal. Four eyes: the person who decides is never the one who proposed (CHECK below and the service).
CREATE TABLE pay_held_payment_decision (
    tenant_id        text        NOT NULL,
    decision_id      text        NOT NULL,
    payment_id       text        NOT NULL,
    outcome          text        NOT NULL CHECK (outcome IN ('RELEASE', 'REFUSE')),
    status           text        NOT NULL CHECK (status IN ('PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'LAPSED')),
    reason           text        NOT NULL,
    proposed_by      text        NOT NULL,
    proposed_by_name text        NOT NULL,
    -- The customer ids the proposer also holds, comma-separated ('' for none): a checker who holds one of them may not decide.
    proposed_by_linked text      NOT NULL,
    proposed_at      timestamptz NOT NULL,
    decided_by       text,
    decided_by_name  text,
    decided_at       timestamptz,
    decision_reason  text,
    held_at          timestamptz NOT NULL,
    hold_ends_at     timestamptz NOT NULL,
    version          bigint      NOT NULL,
    PRIMARY KEY (tenant_id, decision_id),
    CHECK (decided_by IS NULL OR decided_by <> proposed_by),
    CHECK ((status IN ('APPROVED', 'REJECTED')) = (decided_by IS NOT NULL)),
    CHECK ((status = 'PENDING_APPROVAL') = (decided_at IS NULL)),
    CHECK (status <> 'REJECTED' OR decision_reason IS NOT NULL)
);
-- At most one proposal waits per payment.
CREATE UNIQUE INDEX pay_held_payment_decision_waiting ON pay_held_payment_decision (tenant_id, payment_id) WHERE status = 'PENDING_APPROVAL';
CREATE INDEX pay_held_payment_decision_list ON pay_held_payment_decision (tenant_id, proposed_at DESC, decision_id DESC);
CREATE INDEX pay_held_payment_decision_payment ON pay_held_payment_decision (tenant_id, payment_id, proposed_at DESC);

-- Append-only: who proposed, who decided, when, why and the outcome, one row per step. A refused attempt is a REFUSED row with the step tried
-- and the refusal code in detail; it is written in its own transaction, so it stays when the attempt rolls back.
CREATE TABLE pay_held_payment_audit (
    tenant_id        text        NOT NULL,
    audit_id         text        NOT NULL,
    decision_id      text,
    payment_id       text        NOT NULL,
    action           text        NOT NULL CHECK (action IN ('PROPOSED', 'APPROVED', 'REJECTED', 'LAPSED', 'REFUSED')),
    step             text        CHECK (step IN ('PROPOSE', 'APPROVE', 'REJECT', 'CLEAR_REVIEW')),
    outcome          text,
    actor            text        NOT NULL,
    actor_name       text        NOT NULL,
    actor_role       text        NOT NULL,
    proposed_by      text,
    proposed_by_name text,
    decided_by       text,
    decided_by_name  text,
    detail           text,
    at               timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id),
    CHECK ((action = 'REFUSED') = (step IS NOT NULL)),
    CHECK (action = 'REFUSED' OR (decision_id IS NOT NULL AND outcome IS NOT NULL AND proposed_by IS NOT NULL AND proposed_by_name IS NOT NULL))
);
CREATE INDEX pay_held_payment_audit_payment ON pay_held_payment_audit (tenant_id, payment_id, at, audit_id);

CREATE FUNCTION pay_held_payment_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_held_payment_audit is append-only';
END $$;

CREATE TRIGGER pay_held_payment_audit_no_change BEFORE UPDATE OR DELETE ON pay_held_payment_audit
    FOR EACH ROW EXECUTE FUNCTION pay_held_payment_audit_immutable();
CREATE TRIGGER pay_held_payment_audit_no_truncate BEFORE TRUNCATE ON pay_held_payment_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_held_payment_audit_immutable();
