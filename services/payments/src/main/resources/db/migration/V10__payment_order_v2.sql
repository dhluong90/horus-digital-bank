-- Payment Order v2 (ADR-0008, ADR-0009, #274): the v2 states, the single hub submission (D-082, D-083), the channel hold
-- of pattern B (D-080) and the inbox of hub events. v1 rows stay as they are (api_version 1) and read through the v2 API.
ALTER TABLE pay_order DROP CONSTRAINT IF EXISTS pay_order_status_check;
ALTER TABLE pay_order ADD CONSTRAINT pay_order_status_check CHECK (
    status IN (
        'CREATED', 'INITIATED', 'VALIDATED', 'PENDING_REVIEW', 'BLOCKED', 'PENDING_AUTH', 'EXPIRED', 'AUTHORISED',
        'RESERVED', 'SCHEDULED', 'ROUTED', 'SENT', 'UNKNOWN', 'COMPLETED', 'SETTLED', 'REJECTED', 'FAILED', 'RETURNED'
    )
);

ALTER TABLE pay_order
    ADD COLUMN api_version              smallint NOT NULL DEFAULT 1,
    ADD COLUMN payee_id                 text,
    ADD COLUMN debtor_name              text,
    ADD COLUMN creditor                 jsonb,
    ADD COLUMN creditor_reference       text,
    ADD COLUMN creditor_display_name    text,
    ADD COLUMN requested_execution_date date,
    ADD COLUMN hub_pending              boolean NOT NULL DEFAULT false,
    ADD COLUMN limit_reservation_id     text,
    ADD COLUMN hold_reference           text,
    ADD COLUMN hold_consumed_by_hub     boolean,
    ADD COLUMN hold_released            boolean NOT NULL DEFAULT false,
    ADD COLUMN submission_state         text CHECK (submission_state IN ('SUBMITTED', 'ACKNOWLEDGED', 'UNCONFIRMED')),
    ADD COLUMN submission_key           text,
    ADD COLUMN service_level            text,
    ADD COLUMN hub_reference            text,
    ADD COLUMN hub_status               text,
    ADD COLUMN hub_sequence             bigint,
    ADD COLUMN valid_until              timestamptz,
    ADD COLUMN submitted_at             timestamptz,
    ADD COLUMN status_at                timestamptz,
    ADD COLUMN iso_reason_code          text,
    ADD COLUMN signed_at                timestamptz,
    ADD COLUMN updated_at               timestamptz,
    ADD COLUMN settled_at               timestamptz;

-- Order history of a party, newest first (cursor pagination).
CREATE INDEX pay_order_party_created ON pay_order (tenant_id, party_id, created_at DESC, payment_id DESC);
-- The hold releaser reads only the few orders with a channel hold still to release. It sweeps every tenant, so this index
-- is deliberately not led by tenant_id; each claimed row still carries its tenant into the core-acl call.
CREATE INDEX pay_order_hold_open ON pay_order (updated_at) WHERE hold_reference IS NOT NULL AND hold_released = false;
-- Lease of the hold releaser: a replica claims a row with FOR UPDATE SKIP LOCKED and sets this, so two replicas never
-- release the same hold at once; a crashed replica's claim lapses when the lease passes.
ALTER TABLE pay_order ADD COLUMN hold_release_until timestamptz;

-- A limit reservation is pinned when its order is handed to the hub: the expiry sweep skips it, and only the order's
-- outcome ends it (CONSUMED on settlement, RELEASED on failure). Without the pin a payment still in flight, or settled,
-- would give its amount back to the counter after the reservation's TTL.
ALTER TABLE pay_limit_reservation ADD COLUMN pinned_at timestamptz;
DROP INDEX pay_limit_reservation_expiry_idx;
CREATE INDEX pay_limit_reservation_expiry_idx
    ON pay_limit_reservation (tenant_id, status, expires_at)
    WHERE status = 'RESERVED' AND pinned_at IS NULL;

-- Inbox of payment-hub-acl.events.v1: one row per event id, written in the transaction that applies the event.
CREATE TABLE pay_hub_inbox (
    tenant_id   text        NOT NULL,
    event_id    text        NOT NULL,
    event_type  text        NOT NULL,
    payment_id  text,
    received_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, event_id)
);
