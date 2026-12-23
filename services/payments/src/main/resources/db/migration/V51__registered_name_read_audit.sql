-- Who read the registered payee name (#548): the calling service, the tenant, the lookup and the time. It never holds the name.
-- Append-only, like the other audit tables. Additive. Rollback: DROP TABLE pay_registered_name_read_audit (nothing depends on it).
CREATE TABLE pay_registered_name_read_audit (
    tenant_id text        NOT NULL,
    audit_id  text        NOT NULL,
    lookup_id text        NOT NULL,
    caller    text        NOT NULL,
    found     boolean     NOT NULL,
    at        timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX pay_registered_name_read_audit_lookup ON pay_registered_name_read_audit (tenant_id, lookup_id, at);

CREATE FUNCTION pay_registered_name_read_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_registered_name_read_audit is append-only';
END $$;

CREATE TRIGGER pay_registered_name_read_audit_no_change BEFORE UPDATE OR DELETE ON pay_registered_name_read_audit
    FOR EACH ROW EXECUTE FUNCTION pay_registered_name_read_audit_immutable();
CREATE TRIGGER pay_registered_name_read_audit_no_truncate BEFORE TRUNCATE ON pay_registered_name_read_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_registered_name_read_audit_immutable();
