-- #310: what a case carries beyond the common columns (the biller code and the customer's bill reference of a bill payment).
-- Additive and nullable-safe; rollback: ALTER TABLE prc_payment_case DROP COLUMN attrs (the column holds only these two values).
ALTER TABLE prc_payment_case ADD COLUMN attrs text NOT NULL DEFAULT '{}';
