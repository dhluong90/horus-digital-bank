-- core-acl baseline (lean mode: one squashed baseline, editable until 1.0).
-- The ACL keeps no balances or holds: the core is the book of record. It keeps the idempotency answers and an
-- append-only message log of every call, written before the call (payment flow design 7.7). Keys lead with tenant_id (T-04).

CREATE TABLE cac_idempotency (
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

CREATE TABLE cac_message_log (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id text        NOT NULL,
    reference text,
    idem_key  text        NOT NULL,
    kind      text        NOT NULL,
    detail    text,
    logged_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX cac_message_log_key ON cac_message_log (tenant_id, idem_key, id);
CREATE INDEX cac_message_log_reference ON cac_message_log (tenant_id, reference, id);
