-- The payee of a released PayNow payment is looked up again just before it is sent (#701, D-156). One row per renewal or refusal: which
-- payment and lookup, the submit key, the hub's references and the ends of the check, never a name. Additive, so replicas on the previous
-- release keep working; they do not renew.
-- Rollback: export the table, then DROP TABLE pay_name_check_renewal; DROP FUNCTION pay_name_check_renewal_immutable().
CREATE TABLE pay_name_check_renewal (
    tenant_id      text        NOT NULL,
    renewal_id     text        NOT NULL,
    payment_id     text        NOT NULL,
    lookup_id      text        NOT NULL,
    submit_key     text        NOT NULL,
    outcome        text        NOT NULL CHECK (outcome IN ('RENEWED', 'REFUSED')),
    reason         text,
    old_reference  text        NOT NULL,
    new_reference  text,
    old_expires_at timestamptz NOT NULL,
    new_expires_at timestamptz,
    at             timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, renewal_id),
    CHECK ((outcome = 'REFUSED') = (reason IS NOT NULL)),
    CHECK (outcome = 'REFUSED' OR (new_reference IS NOT NULL AND new_expires_at > at))
);
-- A name check is renewed at most once per payment.
CREATE UNIQUE INDEX pay_name_check_renewal_once ON pay_name_check_renewal (tenant_id, payment_id) WHERE outcome = 'RENEWED';
CREATE INDEX pay_name_check_renewal_payment ON pay_name_check_renewal (tenant_id, payment_id, at);

CREATE FUNCTION pay_name_check_renewal_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_name_check_renewal is append-only';
END $$;

CREATE TRIGGER pay_name_check_renewal_no_change BEFORE UPDATE OR DELETE ON pay_name_check_renewal
    FOR EACH ROW EXECUTE FUNCTION pay_name_check_renewal_immutable();
CREATE TRIGGER pay_name_check_renewal_no_truncate BEFORE TRUNCATE ON pay_name_check_renewal
    FOR EACH STATEMENT EXECUTE FUNCTION pay_name_check_renewal_immutable();
