CREATE TABLE cus_party (
    tenant_id   text NOT NULL,
    party_id    text NOT NULL,
    full_name   text NOT NULL,
    status      text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'SUSPENDED', 'CLOSED', 'DECEASED')),
    kyc_state   text NOT NULL DEFAULT 'CURRENT' CHECK (kyc_state IN ('CURRENT', 'OVERDUE_GRACE', 'OVERDUE', 'EXPIRED')),
    segment     text NOT NULL DEFAULT 'RETAIL' CHECK (segment IN ('RETAIL', 'MINOR', 'PRESTIGE', 'STAFF', 'BASIC_ONLY', 'NON_RESIDENT')),
    restricted  boolean NOT NULL DEFAULT false,
    channel     text NOT NULL DEFAULT 'PWA' CHECK (channel IN ('PWA', 'API', 'BRANCH', 'UNENROLLED')),
    mobile      text,
    email       text,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, party_id)
);

CREATE TABLE cus_idempotency (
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

CREATE TABLE cus_outbox (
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
CREATE INDEX cus_outbox_pending ON cus_outbox (created_at) WHERE published_at IS NULL;
