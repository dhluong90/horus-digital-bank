-- ADR-0012 slice 1 (#309): the hold ledger, the screening case, maker-checker proposals and the append-only control audit.
-- Additive. cus_party.restricted and cus_party.status become a projection of cus_party_hold, written only by the hold service.
-- Rollback: drop the four new tables and the lifecycle_status column; the projection columns keep their last value
-- (DROP TABLE cus_control_audit needs SET ROLE customer_audit_owner, by design).

-- 1. What the party was before any hold. SUSPENDED is a hold, not a lifecycle state.
ALTER TABLE cus_party ADD COLUMN lifecycle_status text;
UPDATE cus_party SET lifecycle_status = CASE WHEN status = 'SUSPENDED' THEN 'ACTIVE' ELSE status END;
ALTER TABLE cus_party ALTER COLUMN lifecycle_status SET DEFAULT 'ACTIVE';
ALTER TABLE cus_party ALTER COLUMN lifecycle_status SET NOT NULL;
ALTER TABLE cus_party ADD CONSTRAINT cus_party_lifecycle_status_check CHECK (lifecycle_status IN ('ACTIVE', 'CLOSED', 'DECEASED'));

-- 2. One row per active control. No foreign key to cus_party: the service writes holds under the party row lock, and other tests truncate cus_party.
-- One row per active control. The effective restriction is the union of the ACTIVE rows.
CREATE TABLE cus_party_hold (
    tenant_id     text NOT NULL,
    hold_id       text NOT NULL,
    party_id      text NOT NULL,
    kind          text NOT NULL CHECK (kind IN ('RESTRICT', 'SUSPEND', 'INTERIM')),
    source_type   text NOT NULL,   -- CASE, LEGACY, or another control (FRAUD, CONDUCT): a hold is released only by its own source
    source_id     text NOT NULL,
    status        text NOT NULL CHECK (status IN ('ACTIVE', 'RELEASED')),
    actor_type    text NOT NULL CHECK (actor_type IN ('OPERATOR', 'SYSTEM')),
    placed_by     text NOT NULL,
    placed_at     timestamptz NOT NULL,
    released_by   text,
    released_at   timestamptz,
    PRIMARY KEY (tenant_id, hold_id)
);
CREATE INDEX cus_party_hold_active ON cus_party_hold (tenant_id, party_id) WHERE status = 'ACTIVE';
CREATE UNIQUE INDEX cus_party_hold_one_active ON cus_party_hold (tenant_id, party_id, source_type, source_id, kind) WHERE status = 'ACTIVE';

-- Rows that were restricted or suspended before this migration keep their effect under a LEGACY hold.
INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at)
SELECT tenant_id, 'hld-legacy-restrict-' || party_id, party_id, 'RESTRICT', 'LEGACY', party_id, 'ACTIVE', 'SYSTEM', 'migration-v8', now()
FROM cus_party WHERE restricted;
INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at)
SELECT tenant_id, 'hld-legacy-suspend-' || party_id, party_id, 'SUSPEND', 'LEGACY', party_id, 'ACTIVE', 'SYSTEM', 'migration-v8', now()
FROM cus_party WHERE status = 'SUSPENDED';

-- 3. The screening case. version moves on every change, so a proposal bound to an older version is refused.
CREATE TABLE cus_screening_case (
    tenant_id        text NOT NULL,
    case_id          text NOT NULL,
    party_id         text NOT NULL,
    list_id          text NOT NULL,
    entry_id         text NOT NULL,
    entry_version    text NOT NULL,
    status           text NOT NULL CHECK (status IN ('OPEN', 'PROPOSED', 'RESTRICTED', 'LIFT_PROPOSED', 'DISMISSED', 'CLOSED')),
    score            int NOT NULL,
    hit_class        text NOT NULL CHECK (hit_class IN ('POSSIBLE_HIT', 'TRUE_HIT')),
    run_id           text NOT NULL,
    list_versions    jsonb NOT NULL,
    last_seen_run_id text NOT NULL,
    version          bigint NOT NULL,
    opened_at        timestamptz NOT NULL,
    updated_at       timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, case_id)
);
CREATE UNIQUE INDEX cus_screening_case_one_open ON cus_screening_case (tenant_id, party_id, list_id, entry_id, entry_version)
    WHERE status <> 'CLOSED';
CREATE INDEX cus_screening_case_status ON cus_screening_case (tenant_id, status, opened_at);

-- 4. Maker-checker proposals. Immutable after PENDING except the decision columns; content_hash binds action, reason, case and version.
CREATE TABLE cus_control_change (
    tenant_id       text NOT NULL,
    change_id       text NOT NULL,
    case_id         text NOT NULL,
    case_version    bigint NOT NULL,
    party_id        text NOT NULL,
    action          text NOT NULL,
    reason          text NOT NULL,
    content_hash    text NOT NULL,
    status          text NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    maker_id        text NOT NULL,
    checker_id      text,
    decision_reason text,
    proposed_at     timestamptz NOT NULL,
    decided_at      timestamptz,
    PRIMARY KEY (tenant_id, change_id),
    FOREIGN KEY (tenant_id, case_id) REFERENCES cus_screening_case (tenant_id, case_id)
);
CREATE UNIQUE INDEX cus_control_change_one_pending ON cus_control_change (tenant_id, case_id) WHERE status = 'PENDING';

-- 5. The control audit: append-only, enforced by trigger and by grants (ADR-0012 decision 11).
-- prev_hash and hash are nullable until the hash chain ships (a later slice), so no rewrite is needed then.
CREATE TABLE cus_control_audit (
    tenant_id     text NOT NULL,
    audit_id      text NOT NULL,
    actor         text NOT NULL,
    actor_type    text NOT NULL CHECK (actor_type IN ('OPERATOR', 'SYSTEM')),
    event         text NOT NULL,
    subject_type  text NOT NULL,
    subject_id    text NOT NULL,
    run_id        text,
    list_versions jsonb,
    reason_code   text,
    at            timestamptz NOT NULL,
    before_state  jsonb,
    after_state   jsonb,
    prev_hash     text,
    hash          text,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX cus_control_audit_subject ON cus_control_audit (tenant_id, subject_type, subject_id, at);

CREATE FUNCTION cus_control_audit_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'cus_control_audit is append-only: % is refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END;
$$;
CREATE TRIGGER cus_control_audit_no_change BEFORE UPDATE OR DELETE ON cus_control_audit
    FOR EACH ROW EXECUTE FUNCTION cus_control_audit_refuse();
CREATE TRIGGER cus_control_audit_no_truncate BEFORE TRUNCATE ON cus_control_audit
    FOR EACH STATEMENT EXECUTE FUNCTION cus_control_audit_refuse();

-- The table belongs to a role that nobody logs in as, so the owner of the migrations cannot drop the trigger or widen the grants.
-- The migration user is a member of that role only for the length of this migration. The first run needs the right to create a role
-- (or a database administrator creates customer_audit_owner and customer_audit_reader once and grants this user membership).
DO $$
DECLARE
    svc text := current_user;
    sch text := current_schema();
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'customer_audit_owner') THEN
        CREATE ROLE customer_audit_owner NOLOGIN;
    END IF;
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'customer_audit_reader') THEN
        CREATE ROLE customer_audit_reader NOLOGIN;
    END IF;
    EXECUTE format('GRANT customer_audit_owner TO %I', svc);
    EXECUTE format('GRANT USAGE, CREATE ON SCHEMA %I TO customer_audit_owner', sch);
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO customer_audit_reader', sch);
    ALTER TABLE cus_control_audit OWNER TO customer_audit_owner;
    ALTER FUNCTION cus_control_audit_refuse() OWNER TO customer_audit_owner;
    SET LOCAL ROLE customer_audit_owner;
    REVOKE ALL ON cus_control_audit FROM PUBLIC;
    EXECUTE format('REVOKE ALL ON cus_control_audit FROM %I', svc);
    EXECUTE format('GRANT SELECT, INSERT ON cus_control_audit TO %I', svc);
    GRANT SELECT ON cus_control_audit TO customer_audit_reader;
    RESET ROLE;
    EXECUTE format('REVOKE customer_audit_owner FROM %I', svc);
END;
$$;
