-- #291: a payment to an account at another bank. creditor_account_id then holds the account number as the customer typed
-- it; the bank and the name the customer typed (no name enquiry yet, #362) sit beside it. Both stay NULL for a payment to
-- an account at this bank. Additive and nullable: nothing to roll back.
ALTER TABLE prc_payment_case
    ADD COLUMN creditor_bank_code text,
    ADD COLUMN creditor_name      text;
