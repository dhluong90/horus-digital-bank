-- payment-hub-acl baseline (lean mode: one squashed baseline, editable until 1.0).
-- The ACL's small database (payment flow design 7.6): submissions, the append-only message log, the inbox on the hub's
-- message id, the idempotency answers and the outbox. Every key and index leads with tenant_id (T-04).

CREATE TABLE pha_submission (
    tenant_id      text        NOT NULL,
    payment_id     text        NOT NULL,
    end_to_end_id  text        NOT NULL,
    uetr           text        NOT NULL,
    service_level  text        NOT NULL,
    valid_until    timestamptz NOT NULL,
    request_hash   text        NOT NULL,
    state          text        NOT NULL,
    hub_reference  text,
    last_status    text,
    correlation_id text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, payment_id),
    UNIQUE (tenant_id, end_to_end_id),
    CHECK (state IN ('SUBMITTING', 'ACKNOWLEDGED', 'REJECTED', 'NOT_SENT', 'UNCONFIRMED', 'REFUSED_VALID_UNTIL'))
);
-- The poller's scan: orders that reached the hub, or may have, with no final status yet.
CREATE INDEX pha_submission_open ON pha_submission (tenant_id, created_at)
    WHERE state IN ('ACKNOWLEDGED', 'UNCONFIRMED') AND (last_status IS NULL OR last_status NOT IN ('ACSC', 'RJCT', 'RETURNED'));

-- Append-only: every submission, answer, hub status, recall request and recall answer, keyed by payment and UETR.
CREATE TABLE pha_message_log (
    id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id  text        NOT NULL,
    payment_id text        NOT NULL,
    uetr       text,
    kind       text        NOT NULL,
    detail     text,
    logged_at  timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX pha_message_log_payment ON pha_message_log (tenant_id, payment_id, id);

CREATE TABLE pha_inbox (
    tenant_id      text        NOT NULL,
    hub_message_id text        NOT NULL,
    received_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, hub_message_id)
);

CREATE TABLE pha_idempotency (
    tenant_id       text        NOT NULL,
    operation       text        NOT NULL,
    idem_key        text        NOT NULL,
    request_hash    text        NOT NULL,
    status          text        NOT NULL,
    response_status int,
    response_body   text,
    claimed_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, operation, idem_key)
);

CREATE TABLE pha_outbox (
    id           text PRIMARY KEY,
    tenant_id    text        NOT NULL,
    topic        text        NOT NULL,
    event_key    text        NOT NULL,
    event_type   text        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    attempts     int         NOT NULL DEFAULT 0
);
CREATE INDEX pha_outbox_pending ON pha_outbox (created_at) WHERE published_at IS NULL;
