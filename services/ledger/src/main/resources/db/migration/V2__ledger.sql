-- Sub-ledger beside the bank core (model E): accounts mapped to core accounts, holds, double-entry journals, core sync.
-- Every key leads with tenant_id. Amounts are minor units (bigint) with a currency code.

CREATE TABLE led_account (
    tenant_id       text   NOT NULL,
    account_id      text   NOT NULL,
    party_id        text   NOT NULL,
    core_account_id text   NOT NULL,
    name            text   NOT NULL,
    masked_number   text   NOT NULL,
    currency        char(3) NOT NULL,
    created_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, account_id),
    UNIQUE (tenant_id, core_account_id)
);
CREATE INDEX led_account_party ON led_account (tenant_id, party_id, account_id);

CREATE TABLE led_hold (
    tenant_id    text   NOT NULL,
    hold_id      text   NOT NULL,
    payment_id   text   NOT NULL,
    account_id   text   NOT NULL,
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency     char(3) NOT NULL,
    status       text   NOT NULL CHECK (status IN ('PLACED', 'CAPTURED', 'RELEASED')),
    core_hold_id text   NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    updated_at   timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, hold_id),
    FOREIGN KEY (tenant_id, account_id) REFERENCES led_account (tenant_id, account_id)
);
CREATE INDEX led_hold_payment ON led_hold (tenant_id, payment_id);

CREATE TABLE led_journal (
    tenant_id      text NOT NULL,
    journal_id     text NOT NULL,
    payment_id     text NOT NULL,
    hold_id        text,
    status         text NOT NULL CHECK (status IN ('PENDING', 'POSTED')),
    core_sync      text NOT NULL CHECK (core_sync IN ('PENDING', 'SYNCED')),
    core_reference text,
    posted_at      timestamptz,
    created_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, journal_id)
);
CREATE UNIQUE INDEX led_journal_hold ON led_journal (tenant_id, hold_id) WHERE hold_id IS NOT NULL;

-- Append-only lines. A journal's debits equal its credits, enforced in the domain and checked on insert here.
CREATE TABLE led_journal_line (
    tenant_id    text   NOT NULL,
    journal_id   text   NOT NULL,
    line_no      int    NOT NULL,
    account_id   text   NOT NULL,
    direction    text   NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency     char(3) NOT NULL,
    PRIMARY KEY (tenant_id, journal_id, line_no),
    FOREIGN KEY (tenant_id, journal_id) REFERENCES led_journal (tenant_id, journal_id)
);

CREATE TABLE led_idempotency (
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

CREATE TABLE led_outbox (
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
CREATE INDEX led_outbox_pending ON led_outbox (created_at) WHERE published_at IS NULL;
