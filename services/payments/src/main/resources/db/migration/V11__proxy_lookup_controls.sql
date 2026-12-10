-- Proxy lookup controls (#364). Forward-only and additive: a new nullable column and a new table, nothing to roll back.

-- The profile method of a resolve-mode lookup; NULL marks a record-mode lookup, which never counts as a name check.
ALTER TABLE pay_proxy_lookup ADD COLUMN method text;

-- Lookup budget of one party: the current fixed window and the attempts counted in it. One row per party per tenant.
CREATE TABLE pay_proxy_lookup_budget (
    tenant_id     text        NOT NULL,
    party_id      text        NOT NULL,
    window_start  timestamptz NOT NULL,
    used          integer     NOT NULL CHECK (used >= 1),
    PRIMARY KEY (tenant_id, party_id)
);
