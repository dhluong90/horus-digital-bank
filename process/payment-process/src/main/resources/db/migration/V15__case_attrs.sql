-- #310: what a case carries beyond the common columns: the biller code and the customer's bill reference of a bill payment.
-- The reference can be a card number, so the service stores it sealed (AES-GCM) and deletes it when the case ends.
-- Additive; PostgreSQL 11 or later adds a column with a constant default without rewriting the table.
-- Rollback: ALTER TABLE prc_payment_case DROP COLUMN attrs (the column holds only these two values).
ALTER TABLE prc_payment_case ADD COLUMN attrs text NOT NULL DEFAULT '{}';
