-- M6 overseas (#338, ADR-0014): once an overseas order holds its creditor digest, nothing the digest covers can change, and the quote it
-- took cannot change or go. The digest is made once at accept from the beneficiary, bank, quote, amount and type; the customer's step-up
-- is bound to it. The service has no update path for these fields; this is the second wall, so a later bug, a script or a hand edit
-- cannot make the signature cover something else. What may still change: status and the columns of the order's life, and the removal of
-- the removal of the sealed beneficiary copies when the order ends (the masked copy, the keyed index and the digest stay). A sealed copy
-- may be removed (null or absent) but never replaced by another value: the hub is paid from these copies, so a value moved in from another
-- order would pay someone else under the same signature.
-- Additive. Rollback: DROP TRIGGER pay_order_creditor_fixed ON pay_order; DROP FUNCTION pay_order_creditor_fixed();
--                     DROP TRIGGER pay_fx_quote_fixed ON pay_fx_quote; DROP FUNCTION pay_fx_quote_fixed();
CREATE FUNCTION pay_order_creditor_fixed() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    sealed_key text;
BEGIN
    IF OLD.creditor ->> 'creditorRef' IS NULL THEN
        RETURN NEW;
    END IF;
    IF NEW.tenant_id IS DISTINCT FROM OLD.tenant_id
       OR NEW.payment_id IS DISTINCT FROM OLD.payment_id
       OR NEW.payment_type IS DISTINCT FROM OLD.payment_type
       OR NEW.party_id IS DISTINCT FROM OLD.party_id
       OR NEW.debtor_account_id IS DISTINCT FROM OLD.debtor_account_id
       OR NEW.amount_minor IS DISTINCT FROM OLD.amount_minor
       OR NEW.currency IS DISTINCT FROM OLD.currency
       OR (NEW.creditor #- '{beneficiary,nameEnc}' #- '{beneficiary,addressEnc}' #- '{beneficiary,accountNumberEnc}' #- '{beneficiary,ibanEnc}')
          IS DISTINCT FROM
          (OLD.creditor #- '{beneficiary,nameEnc}' #- '{beneficiary,addressEnc}' #- '{beneficiary,accountNumberEnc}' #- '{beneficiary,ibanEnc}')
    THEN
        RAISE EXCEPTION 'order % is fixed: its creditor is bound to a digest', OLD.payment_id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    FOREACH sealed_key IN ARRAY ARRAY['nameEnc', 'addressEnc', 'accountNumberEnc', 'ibanEnc'] LOOP
        IF NEW.creditor #> ARRAY['beneficiary', sealed_key] IS NOT NULL
           AND NEW.creditor #> ARRAY['beneficiary', sealed_key] IS DISTINCT FROM OLD.creditor #> ARRAY['beneficiary', sealed_key]
           AND NEW.creditor #>> ARRAY['beneficiary', sealed_key] IS NOT NULL THEN
            RAISE EXCEPTION 'order % is fixed: sealed beneficiary field % cannot be replaced', OLD.payment_id, sealed_key USING ERRCODE = 'integrity_constraint_violation';
        END IF;
    END LOOP;
    RETURN NEW;
END $$;

CREATE TRIGGER pay_order_creditor_fixed BEFORE UPDATE ON pay_order
    FOR EACH ROW EXECUTE FUNCTION pay_order_creditor_fixed();

-- A quote is taken once (payment_id set, bound_at set). Taking it may not alter what was quoted; after that no column changes and the row is kept as the record of what was confirmed.
CREATE FUNCTION pay_fx_quote_fixed() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        IF OLD.payment_id IS NOT NULL THEN
            RAISE EXCEPTION 'quote % is fixed: order % took it', OLD.quote_id, OLD.payment_id USING ERRCODE = 'integrity_constraint_violation';
        END IF;
        RETURN OLD;
    END IF;
    IF OLD.payment_id IS NOT NULL
       OR (NEW.payment_id IS NOT NULL AND ROW(NEW.tenant_id, NEW.quote_id, NEW.party_id, NEW.debtor_account_id, NEW.service_level, NEW.country, NEW.credit_currency,
              NEW.credit_minor, NEW.debit_currency, NEW.converted_minor, NEW.rate, NEW.display_base, NEW.display_quote, NEW.display_rate,
              NEW.fee_options, NEW.quoted_at, NEW.expires_at)
          IS DISTINCT FROM
          ROW(OLD.tenant_id, OLD.quote_id, OLD.party_id, OLD.debtor_account_id, OLD.service_level, OLD.country, OLD.credit_currency,
              OLD.credit_minor, OLD.debit_currency, OLD.converted_minor, OLD.rate, OLD.display_base, OLD.display_quote, OLD.display_rate,
              OLD.fee_options, OLD.quoted_at, OLD.expires_at))
    THEN
        RAISE EXCEPTION 'quote % is fixed', OLD.quote_id USING ERRCODE = 'integrity_constraint_violation';
    END IF;
    RETURN NEW;
END $$;

CREATE TRIGGER pay_fx_quote_fixed BEFORE UPDATE OR DELETE ON pay_fx_quote
    FOR EACH ROW EXECUTE FUNCTION pay_fx_quote_fixed();
