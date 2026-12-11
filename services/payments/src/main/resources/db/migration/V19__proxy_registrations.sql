-- #295: the customer's PayNow proxies linked through the hub. The full mobile number or NRIC is not stored here (personal
-- data); only a masked form for the list, and the hub's registration id for removal. authorisation_ref is the iam challenge
-- id that approved the registration, the audit link to the customer's step-up.
-- Additive table; rollback is DROP TABLE pay_proxy_registration (no other object depends on it).
CREATE TABLE pay_proxy_registration (
    tenant_id           text        NOT NULL,
    registration_id     text        NOT NULL,
    party_id            text        NOT NULL,
    proxy_type          text        NOT NULL CHECK (proxy_type IN ('MOBILE', 'NRIC')),
    masked_proxy        text        NOT NULL,
    account_id          text        NOT NULL,
    masked_name         text        NOT NULL,
    hub_registration_id text        NOT NULL,
    authorisation_ref   text        NOT NULL,
    status              text        NOT NULL CHECK (status IN ('ACTIVE', 'REMOVED')),
    registered_at       timestamptz NOT NULL,
    removed_at          timestamptz,
    PRIMARY KEY (tenant_id, registration_id),
    UNIQUE (tenant_id, hub_registration_id)
);

CREATE INDEX pay_proxy_registration_party ON pay_proxy_registration (tenant_id, party_id, status);
