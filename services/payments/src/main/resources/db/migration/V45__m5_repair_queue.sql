-- M5 repair queue (#328, D-124, D-125, D-126). Additive tables only; V45 to V47 belong to this work, V42 to V44 to M6.
-- Rollback: DROP TABLE pay_repair_audit, pay_repair_hub_check, pay_repair_case (nothing else depends on them). A case already
-- approved has changed its order through the order's own events, which a drop does not undo.

-- A payment that waits for people. Four eyes: the approver is never the person who prepared (CHECK below and the service). The lease
-- is the claim of one maker for a time (D-124); a lease that has run out is a free case. A rejected case returns to OPEN, unclaimed,
-- with the reason kept (D-125).
CREATE TABLE pay_repair_case (
    tenant_id            text        NOT NULL,
    case_id              text        NOT NULL,
    payment_id           text        NOT NULL,
    kind                 text        NOT NULL,
    reason_code          text        NOT NULL,
    reason_text          text,
    status               text        NOT NULL CHECK (status IN ('OPEN', 'AWAITING_APPROVAL', 'DONE')),
    currency             char(3)     NOT NULL,
    amount_minor         bigint      NOT NULL CHECK (amount_minor > 0),
    opened_at            timestamptz NOT NULL,
    claimed_by           text,
    claimed_by_name      text,
    claimed_at           timestamptz,
    lease_until          timestamptz,
    prepared_action      text CHECK (prepared_action IN ('RELEASE', 'RESOLVE_SETTLED', 'RESOLVE_FAILED', 'RAISE_MONEY_CASE')),
    prepared_by          text,
    prepared_by_name     text,
    prepared_at          timestamptz,
    prepared_reason_code text,
    prepared_note        text,
    prepared_check_id    text,
    decided_by           text,
    decided_by_name      text,
    decided_at           timestamptz,
    outcome              text CHECK (outcome IN ('RELEASED', 'SETTLED', 'FAILED', 'MONEY_CASE_RAISED', 'SUPERSEDED')),
    reject_count         integer     NOT NULL DEFAULT 0,
    last_reject_reason   text,
    last_rejected_by     text,
    last_rejected_at     timestamptz,
    flagged_for_supervisor boolean   NOT NULL DEFAULT false,
    version              bigint      NOT NULL DEFAULT 0,
    PRIMARY KEY (tenant_id, case_id),
    CHECK (decided_by IS NULL OR prepared_by IS NULL OR decided_by <> prepared_by),
    CHECK (status <> 'AWAITING_APPROVAL' OR (prepared_by IS NOT NULL AND prepared_action IS NOT NULL))
);
-- At most one case per payment that is not done.
CREATE UNIQUE INDEX pay_repair_case_open_payment ON pay_repair_case (tenant_id, payment_id) WHERE status <> 'DONE';
-- The queue, oldest first, with a stable cursor.
CREATE INDEX pay_repair_case_queue ON pay_repair_case (tenant_id, status, opened_at, case_id);
CREATE INDEX pay_repair_case_payment ON pay_repair_case (tenant_id, payment_id, opened_at);

-- The hub's stored answers (D-126). An operator cannot type "settled": only a row here is evidence, and the checker reads it.
CREATE TABLE pay_repair_hub_check (
    tenant_id       text        NOT NULL,
    check_id        text        NOT NULL,
    case_id         text        NOT NULL,
    payment_id      text        NOT NULL,
    hub_status      text        NOT NULL,
    hub_reference   text,
    hub_status_at   timestamptz,
    submission_seen boolean     NOT NULL,
    final_status    boolean     NOT NULL,
    reason_code     text,
    iso_reason_code text,
    checked_at      timestamptz NOT NULL,
    checked_by      text        NOT NULL,
    source          text        NOT NULL CHECK (source IN ('OPERATOR_CHECK', 'APPROVAL_RECHECK')),
    PRIMARY KEY (tenant_id, check_id)
);
CREATE INDEX pay_repair_hub_check_case ON pay_repair_hub_check (tenant_id, case_id, checked_at DESC, check_id DESC);

-- Append-only trail of every claim, check, preparation, approval and rejection, with the person and, on a decision, the other person.
CREATE TABLE pay_repair_audit (
    tenant_id    text        NOT NULL,
    audit_id     text        NOT NULL,
    case_id      text        NOT NULL,
    payment_id   text        NOT NULL,
    action       text        NOT NULL,
    actor        text        NOT NULL,
    actor_name   text        NOT NULL,
    actor_role   text        NOT NULL,
    other_actor  text,
    other_name   text,
    detail       text,
    at           timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX pay_repair_audit_case ON pay_repair_audit (tenant_id, case_id, at, audit_id);
CREATE INDEX pay_repair_audit_payment ON pay_repair_audit (tenant_id, payment_id, at, audit_id);

CREATE FUNCTION pay_repair_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_repair_audit is append-only';
END $$;

CREATE TRIGGER pay_repair_audit_no_change BEFORE UPDATE OR DELETE ON pay_repair_audit
    FOR EACH ROW EXECUTE FUNCTION pay_repair_audit_immutable();
CREATE TRIGGER pay_repair_audit_no_truncate BEFORE TRUNCATE ON pay_repair_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_repair_audit_immutable();
