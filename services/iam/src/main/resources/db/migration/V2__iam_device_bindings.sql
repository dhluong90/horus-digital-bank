CREATE TABLE iam_device_binding (
    tenant_id    text NOT NULL,
    party_id     text NOT NULL,
    device_id    text NOT NULL,
    device_label text NOT NULL,
    status       text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'REVOKED')),
    activated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, party_id, device_id)
);

CREATE TABLE iam_idempotency (
    tenant_id       text NOT NULL,
    operation       text NOT NULL,
    idem_key        text NOT NULL,
    request_hash    text NOT NULL,
    status          text NOT NULL,
    response_status int,
    response_body   text,
    claimed_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, operation, idem_key)
);

CREATE TABLE iam_outbox (
    id           text PRIMARY KEY,
    tenant_id    text NOT NULL,
    topic        text NOT NULL,
    event_key    text NOT NULL,
    event_type   text NOT NULL,
    payload      jsonb NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    attempts     int NOT NULL DEFAULT 0
);
CREATE INDEX iam_outbox_pending ON iam_outbox (created_at) WHERE published_at IS NULL;
