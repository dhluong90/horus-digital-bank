-- #310: a biller of the bank's own directory is a UTILITY; the card and loan processor's billers (OWN_CARD, OWN_LOAN) come from core-acl and
-- are not stored here. reference_check names an extra check digit rule (LUHN) beside reference_regex.
-- Rollback: ALTER TABLE pay_biller DROP COLUMN reference_check, DROP COLUMN kind;
ALTER TABLE pay_biller ADD COLUMN kind text NOT NULL DEFAULT 'UTILITY';
ALTER TABLE pay_biller ADD COLUMN reference_check text;
