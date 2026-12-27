-- Two people decide a payment held for a check (#676, D-148, D-149). Additive only, so replicas on the previous release keep working.
-- Rollback: DROP TABLE pay_held_payment_audit, pay_held_payment_decision; DROP FUNCTION pay_held_payment_audit_immutable();
-- ALTER TABLE pay_held_payment DROP COLUMN waited_from.
-- Export the audit first. A decision already approved has moved its order, which a drop does not undo.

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

-- Set to held_at when the caller of the hold said that it waits for the decision and sends the payment on (waitsForDecision). The payment
-- can be let go only while the two are equal. A yes/no column would keep an old yes when a replica that has V54 but not this change holds
-- the same payment again: it moves held_at and does not know this column, so the two then differ. A replica from before V54 does not write
-- this table at all, so the row of an earlier hold stays as it was: finish the rollout before relying on it. Null, the default, means no.
ALTER TABLE pay_held_payment ADD COLUMN waited_from timestamptz;
