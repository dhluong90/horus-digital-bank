-- Payment orders: the lifecycle record of each payment. Every key leads with tenant_id.
CREATE TABLE pay_order (
    tenant_id        text   NOT NULL,
    payment_id       text   NOT NULL,
    payment_type     text   NOT NULL,
    party_id         text   NOT NULL,
    debtor_account_id   text NOT NULL,
    creditor_account_id text NOT NULL,
    amount_minor     bigint NOT NULL CHECK (amount_minor > 0),
    currency         char(3) NOT NULL,
    remittance_info  text,
    end_to_end_id    text,
    uetr             text   NOT NULL,
    status           text   NOT NULL CHECK (status IN ('CREATED', 'COMPLETED', 'REJECTED')),
    business_date    date   NOT NULL,
    hold_id          text,
    journal_id       text,
    reason_code      text,
    reason_message   text,
    created_at       timestamptz NOT NULL,
    completed_at     timestamptz,
    PRIMARY KEY (tenant_id, payment_id)
);
-- The daily total reads this index: one party, one business day, live orders only.
CREATE INDEX pay_order_party_day ON pay_order (tenant_id, party_id, business_date, payment_type, status);

CREATE TABLE pay_idempotency (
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

CREATE TABLE pay_outbox (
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
CREATE INDEX pay_outbox_pending ON pay_outbox (created_at) WHERE published_at IS NULL;
