CREATE TABLE pay_limit_counter (
    tenant_id      text        NOT NULL,
    party_id       text        NOT NULL,
    limit_type     text        NOT NULL,
    business_date  date        NOT NULL,
    currency       char(3)     NOT NULL,
    reserved_minor bigint      NOT NULL DEFAULT 0 CHECK (reserved_minor >= 0),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, party_id, limit_type, business_date, currency)
);

CREATE TABLE pay_limit_reservation (
    tenant_id       text        NOT NULL,
    reservation_id  text        NOT NULL,
    reservation_key text        NOT NULL,
    payment_id      text,
    party_id        text        NOT NULL,
    limit_type      text        NOT NULL,
    business_date   date        NOT NULL,
    amount_minor    bigint      NOT NULL CHECK (amount_minor > 0),
    currency        char(3)     NOT NULL,
    limit_minor     bigint      NOT NULL CHECK (limit_minor > 0),
    status          text        NOT NULL CHECK (status IN ('RESERVED', 'RELEASED', 'EXPIRED', 'CONSUMED')),
    expires_at      timestamptz NOT NULL,
    created_at      timestamptz NOT NULL,
    released_at     timestamptz,
    PRIMARY KEY (tenant_id, reservation_id)
);

CREATE UNIQUE INDEX pay_limit_reservation_key_idx
    ON pay_limit_reservation (tenant_id, reservation_key);

CREATE INDEX pay_limit_reservation_expiry_idx
    ON pay_limit_reservation (tenant_id, status, expires_at)
    WHERE status = 'RESERVED';
