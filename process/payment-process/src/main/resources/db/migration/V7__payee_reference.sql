-- #294: a payment to a saved payee carries the payee id to payments, which asks customer whether it is the first payment.
-- Additive and nullable (NULL for a payment typed in): nothing to roll back.
ALTER TABLE prc_payment_case
    ADD COLUMN payee_id text;
