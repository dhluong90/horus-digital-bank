-- #310: a biller of the bank's own directory is a UTILITY; the card and loan processor's billers (OWN_CARD, OWN_LOAN) come from core-acl and
-- are not stored here. reference_check names an extra check digit rule (LUHN) beside reference_regex.
-- Both columns are ADD COLUMN with a constant default (or none): PostgreSQL 11 or later adds them without rewriting the table.
-- The kinds are D-087: the card or loan processor settles a payment to the bank's own card or loan.
-- Rollback: ALTER TABLE pay_biller DROP COLUMN reference_check, DROP COLUMN kind;
ALTER TABLE pay_biller ADD COLUMN kind text NOT NULL DEFAULT 'UTILITY';
ALTER TABLE pay_biller ADD COLUMN reference_check text;
