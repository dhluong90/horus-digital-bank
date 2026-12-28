-- The name check of an account at this bank (#744). A customer is shown the holder's name masked; the full name the core answered is kept
-- here, server-side only, so the payment that follows is screened and ordered with it. One row per customer and account: a new check
-- replaces the last one. It counts until expires_at. The same protection as pay_proxy_lookup.payee_name_registered (V50): read by a service
-- scope only, every read on the trail (pay_registered_name_read_audit, kind OWN_BANK_NAME), never logged, in no event.
-- Additive: replicas on the previous release do not write or read it. Rollback: DROP TABLE pay_own_bank_name_check and the two columns below (nothing depends on them).
CREATE TABLE pay_own_bank_name_check (
    tenant_id       text        NOT NULL,
    party_id        text        NOT NULL,
    account_id      text        NOT NULL,
    name_registered text        NOT NULL,
    checked_at      timestamptz NOT NULL,
    expires_at      timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, party_id, account_id),
    CHECK (expires_at > checked_at)
);

-- The trail of a read of this kind also names the customer it was made for, and as what the bank knew the payee
-- (SAVED_PAYEE, PLAN; null for a payee known by the name check only).
ALTER TABLE pay_registered_name_read_audit
    ADD COLUMN party_id text,
    ADD COLUMN known_as text;
