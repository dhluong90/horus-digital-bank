-- #437: a payment to a PayNow proxy or a scanned SGQR carries the customer's confirmed name check (proxy_lookup_id) and, for a QR,
-- the scanned payload (qr_payload, personal data: never logged, never returned). It has no creditor account here, so creditor_account_id
-- may be NULL. Additive. Rollback: delete or finish the proxy rows (creditor_account_id IS NULL), then drop the two columns and SET NOT NULL again.
ALTER TABLE prc_payment_case
    ADD COLUMN proxy_lookup_id text,
    ADD COLUMN qr_payload      text,
    ALTER COLUMN creditor_account_id DROP NOT NULL;
