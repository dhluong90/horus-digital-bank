-- #437: a payment to a PayNow proxy or a scanned SGQR carries the customer's confirmed name check (proxy_lookup_id) and, for a QR,
-- an opaque reference (qr_ref) to the scanned payload. The payload is personal data: it waits in prc_qr_payload only until payments has
-- answered the order, so it is never a case column, a process variable or a job input (the engine keeps those). The row is deleted when
-- the order call is done; expires_at bounds a row an interrupted instance leaves behind, and every insert removes the expired ones.
-- A proxy or QR case has no creditor account here, so creditor_account_id may be NULL. Additive.
-- Rollback: delete or finish the proxy rows (creditor_account_id IS NULL), then drop prc_qr_payload and the two columns and SET NOT NULL again.
ALTER TABLE prc_payment_case
    ADD COLUMN proxy_lookup_id text,
    ADD COLUMN qr_ref          text,
    ALTER COLUMN creditor_account_id DROP NOT NULL;

CREATE TABLE prc_qr_payload (
    tenant_id  text        NOT NULL,
    qr_ref     text        NOT NULL,
    payment_id text        NOT NULL,
    payload    text        NOT NULL,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, qr_ref)
);
CREATE INDEX prc_qr_payload_expiry ON prc_qr_payload (expires_at);
