-- M4 (#318 to #322): a hub return held until the order settles, recall cases (D-113), and the customer's alerts (D-115).
-- Version V40 is chosen clear of the GIRO and bill work in flight (V32 and up) and is rebased if theirs merge first.
-- Additive tables only. Rollback: DROP TABLE pay_recall_audit, pay_recall, pay_alert, pay_order_return (nothing else depends on
-- them); a recall already sent to the hub then has to be read there by its recall id.

-- One hub return per order. HELD while the order has not settled yet (the hub's return can overtake its settlement); the
-- settlement applies it. APPLIED once the order is RETURNED. The primary key makes a second return of the order a no-op.
CREATE TABLE pay_order_return (
    tenant_id        text        NOT NULL,
    payment_id       text        NOT NULL,
    event_id         text        NOT NULL,
    state            text        NOT NULL CHECK (state IN ('HELD', 'APPLIED')),
    hub_reference    text,
    return_reference text,
    recall_id        text,
    reason_code      text,
    iso_reason_code  text,
    hub_sequence     bigint,
    status_at        timestamptz,
    held_at          timestamptz NOT NULL,
    applied_at       timestamptz,
    PRIMARY KEY (tenant_id, payment_id)
);
CREATE INDEX pay_order_return_ref ON pay_order_return (tenant_id, return_reference) WHERE return_reference IS NOT NULL;

-- A recall case (D-113). A service-owned case, not a process: the state lives here and the service drives it to the hub and back. maker_id is the customer, checker_id the operator: never the same identity (four eyes).
CREATE TABLE pay_recall (
    tenant_id        text        NOT NULL,
    recall_id        text        NOT NULL,
    payment_id       text        NOT NULL,
    party_id         text        NOT NULL,
    reason           text        NOT NULL,
    iso_reason       text        NOT NULL,
    evidence         text,
    status           text        NOT NULL CHECK (status IN ('REQUESTED', 'APPROVED', 'REJECTED', 'SENT', 'ACCEPTED', 'REFUSED')),
    maker_id         text        NOT NULL,
    checker_id       text,
    decision_reason  text,
    hub_recall_id    text,
    case_reference   text        NOT NULL,
    refusal_code     text,
    requested_at     timestamptz NOT NULL,
    decided_at       timestamptz,
    sent_at          timestamptz,
    answered_at      timestamptz,
    -- Retry of an APPROVED case the hub has not taken (sweeper, SKIP LOCKED). send_attempts counts failed sends; next_send_at is
    -- the earliest next try (also the lease of the replica that holds the case); send_stalled_at is set when the attempts ran out.
    send_attempts    integer     NOT NULL DEFAULT 0,
    next_send_at     timestamptz,
    send_stalled_at  timestamptz,
    PRIMARY KEY (tenant_id, recall_id),
    CHECK (checker_id IS NULL OR checker_id <> maker_id)
);
-- At most one case per payment that is not finished.
CREATE UNIQUE INDEX pay_recall_open_payment ON pay_recall (tenant_id, payment_id) WHERE status IN ('REQUESTED', 'APPROVED', 'SENT');
CREATE INDEX pay_recall_party ON pay_recall (tenant_id, party_id, requested_at DESC);
CREATE INDEX pay_recall_send_due ON pay_recall (next_send_at, decided_at) WHERE status = 'APPROVED' AND send_stalled_at IS NULL;
CREATE INDEX pay_recall_hub ON pay_recall (tenant_id, hub_recall_id) WHERE hub_recall_id IS NOT NULL;

CREATE TABLE pay_recall_audit (
    audit_id   bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id  text        NOT NULL,
    recall_id  text        NOT NULL,
    action     text        NOT NULL,
    actor      text        NOT NULL,
    detail     text,
    at         timestamptz NOT NULL
);
CREATE INDEX pay_recall_audit_recall ON pay_recall_audit (tenant_id, recall_id, audit_id);

CREATE FUNCTION pay_recall_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_recall_audit is append-only';
END $$;
CREATE TRIGGER pay_recall_audit_no_change BEFORE UPDATE OR DELETE ON pay_recall_audit
    FOR EACH ROW EXECUTE FUNCTION pay_recall_audit_immutable();
CREATE TRIGGER pay_recall_audit_no_truncate BEFORE TRUNCATE ON pay_recall_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_recall_audit_immutable();

-- The customer's alert list. One alert per (kind, source): the hub reference of an inbound credit, the payment of a return. The
-- payer's note is never stored here (D-115); the counterparty is the masked name the hub gave.
CREATE TABLE pay_alert (
    tenant_id        text        NOT NULL,
    alert_id         text        NOT NULL,
    party_id         text        NOT NULL,
    kind             text        NOT NULL,
    source_key       text        NOT NULL,
    payment_id       text,
    account_id       text,
    currency         char(3),
    amount_minor     bigint,
    counterparty     text,
    reason_code      text,
    title            text        NOT NULL,
    body             text        NOT NULL,
    created_at       timestamptz NOT NULL,
    read_at          timestamptz,
    PRIMARY KEY (tenant_id, alert_id),
    UNIQUE (tenant_id, kind, source_key)
);
CREATE INDEX pay_alert_party ON pay_alert (tenant_id, party_id, created_at DESC, alert_id DESC);
