-- Proxy lookup records confirmed once by lookupId (W12). Every key leads with tenant_id.
CREATE TABLE pay_proxy_lookup (
    tenant_id          text        NOT NULL,
    lookup_id          text        NOT NULL,
    party_id           text,
    proxy_type         text        NOT NULL,
    proxy_value        text        NOT NULL,
    bank_code          text,
    account_number     text,
    payee_name_masked  text,
    on_us              boolean     NOT NULL DEFAULT false,
    status             text        NOT NULL CHECK (status IN ('PENDING', 'CONFIRMED', 'EXPIRED')),
    expires_at         timestamptz NOT NULL,
    created_at         timestamptz NOT NULL,
    confirmed_at       timestamptz,
    PRIMARY KEY (tenant_id, lookup_id)
);

CREATE INDEX pay_proxy_lookup_party_idx
    ON pay_proxy_lookup (tenant_id, party_id, created_at DESC);
