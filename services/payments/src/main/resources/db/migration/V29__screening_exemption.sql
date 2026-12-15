-- #309 D4, D-110 condition 8: the record of an own-account move that skipped counterparty name screening. One row per payment, written
-- by payments when payment-process proves the exemption; append-only, so an auditor can list every payment that skipped screening, why,
-- and under which product allow-list. Additive table. Rollback: DROP TABLE pay_screening_exemption (nothing depends on it).
CREATE TABLE pay_screening_exemption (
    tenant_id           text        NOT NULL,
    payment_id          text        NOT NULL,
    customer_id         text        NOT NULL,
    debtor_account_id   text        NOT NULL,
    creditor_account_id text        NOT NULL,
    payment_type        text        NOT NULL,
    screening           text        NOT NULL CHECK (screening = 'EXEMPT_OWN_ACCOUNT'),
    rule_id             text        NOT NULL,
    own_account_products text       NOT NULL,
    actor               text        NOT NULL,
    correlation_id      text,
    recorded_at         timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, payment_id)
);

CREATE FUNCTION pay_screening_exemption_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_screening_exemption is append-only';
END $$;

CREATE TRIGGER pay_screening_exemption_no_change BEFORE UPDATE OR DELETE ON pay_screening_exemption
    FOR EACH ROW EXECUTE FUNCTION pay_screening_exemption_immutable();

-- TRUNCATE skips row triggers, so it is blocked by a statement trigger of its own.
CREATE TRIGGER pay_screening_exemption_no_truncate BEFORE TRUNCATE ON pay_screening_exemption
    FOR EACH STATEMENT EXECUTE FUNCTION pay_screening_exemption_immutable();
