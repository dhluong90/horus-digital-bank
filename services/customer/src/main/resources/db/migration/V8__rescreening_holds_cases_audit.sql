-- ADR-0012 slice 1 (#309): the hold ledger, the screening case, maker-checker proposals and the append-only control audit.
-- Additive. cus_party.restricted and cus_party.status become a projection of cus_party_hold, derived and enforced by triggers.
-- Rollback (by the migrator, a deliberate DBA act): drop the three new customer tables and the lifecycle_status column and the guard
-- triggers; the projection columns keep their last value. The audit table lives in schema customer_audit and is dropped only by
-- SET ROLE customer_audit_owner, by design.
--
-- Roles (cluster-wide, shared by every customer database in one cluster). A DBA creates them once:
--   customer_audit_owner  NOLOGIN, owns schema customer_audit and the audit table
--   customer_audit_reader NOLOGIN, may SELECT the audit
--   the migrator (runs Flyway, owns schema customer) is a member of customer_audit_owner WITH INHERIT FALSE, SET TRUE
--   the runtime role (placeholder runtime_role) has DML only: no DDL, no ownership, no role membership
-- This migration never grants itself a role it was not given. If runtime_role is empty (dev and tests), the migrator is also the runtime.

DO $$
DECLARE
    r  text;
    rt text := NULLIF('${runtime_role}', '');
BEGIN
    FOREACH r IN ARRAY ARRAY['customer_audit_owner', 'customer_audit_reader'] LOOP
        IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = r) THEN
            BEGIN
                EXECUTE format('CREATE ROLE %I NOLOGIN', r);
            EXCEPTION WHEN insufficient_privilege THEN
                RAISE EXCEPTION 'role % does not exist and % may not create it. A DBA must run once: CREATE ROLE % NOLOGIN;', r, current_user, r;
            END;
        END IF;
    END LOOP;
    IF NOT pg_has_role(current_user, 'customer_audit_owner', 'SET') THEN
        BEGIN
            EXECUTE format('GRANT customer_audit_owner TO %I WITH INHERIT FALSE, SET TRUE', current_user);
        EXCEPTION WHEN insufficient_privilege THEN
            RAISE EXCEPTION '% is not allowed to SET ROLE customer_audit_owner. A DBA must run once: GRANT customer_audit_owner TO % WITH INHERIT FALSE, SET TRUE;', current_user, current_user;
        END;
    END IF;
    IF rt IS NOT NULL AND NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = rt) THEN
        RAISE EXCEPTION 'runtime role % does not exist. A DBA must create it (LOGIN, no CREATEROLE) before this migration.', rt;
    END IF;
END;
$$;

-- 1. What the party was before any hold. SUSPENDED is a hold, not a lifecycle state.
ALTER TABLE cus_party ADD COLUMN lifecycle_status text;
UPDATE cus_party SET lifecycle_status = CASE WHEN status = 'SUSPENDED' THEN 'ACTIVE' ELSE status END;
ALTER TABLE cus_party ALTER COLUMN lifecycle_status SET DEFAULT 'ACTIVE';
ALTER TABLE cus_party ALTER COLUMN lifecycle_status SET NOT NULL;
ALTER TABLE cus_party ADD CONSTRAINT cus_party_lifecycle_status_check CHECK (lifecycle_status IN ('ACTIVE', 'CLOSED', 'DECEASED'));

-- 2. One row per active control. The key to cus_party is kept (ON DELETE RESTRICT): a hold can never point at a missing or reused party.
-- If this module ever moves out of the customer service, the key is replaced by an ACL check on the party (see README).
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
    PRIMARY KEY (tenant_id, hold_id),
    FOREIGN KEY (tenant_id, party_id) REFERENCES cus_party (tenant_id, party_id) ON DELETE RESTRICT,
    CHECK (status <> 'RELEASED' OR (released_by IS NOT NULL AND released_at IS NOT NULL))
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
    PRIMARY KEY (tenant_id, case_id),
    UNIQUE (tenant_id, case_id, party_id),
    FOREIGN KEY (tenant_id, party_id) REFERENCES cus_party (tenant_id, party_id) ON DELETE RESTRICT
);
CREATE UNIQUE INDEX cus_screening_case_one_open ON cus_screening_case (tenant_id, party_id, list_id, entry_id, entry_version)
    WHERE status <> 'CLOSED';
CREATE INDEX cus_screening_case_status ON cus_screening_case (tenant_id, status, opened_at);

-- 4. Maker-checker proposals. Immutable except the decision columns (trigger below); content_hash is an HMAC over tenant, party, maker, action, reason, case and version.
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
    -- the change's party must be its case's party, and the party must exist
    FOREIGN KEY (tenant_id, case_id, party_id) REFERENCES cus_screening_case (tenant_id, case_id, party_id) ON DELETE RESTRICT,
    FOREIGN KEY (tenant_id, party_id) REFERENCES cus_party (tenant_id, party_id) ON DELETE RESTRICT,
    CHECK (status = 'PENDING' OR (checker_id IS NOT NULL AND decided_at IS NOT NULL))
);
CREATE UNIQUE INDEX cus_control_change_one_pending ON cus_control_change (tenant_id, case_id) WHERE status = 'PENDING';

-- 5. Guards on the three ledger tables. Triggers belong to the migrator, so the runtime role cannot drop them; ENABLE ALWAYS keeps them
-- on under session_replication_role = replica.

-- 5a. Holds and proposals are append-only for everyone: no DELETE, and UPDATE only of the decision columns.
CREATE FUNCTION cus_party_hold_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'cus_party_hold is append-only: DELETE is refused' USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF OLD.status = 'RELEASED'
       OR (NEW.tenant_id, NEW.hold_id, NEW.party_id, NEW.kind, NEW.source_type, NEW.source_id, NEW.actor_type, NEW.placed_by, NEW.placed_at)
          IS DISTINCT FROM (OLD.tenant_id, OLD.hold_id, OLD.party_id, OLD.kind, OLD.source_type, OLD.source_id, OLD.actor_type, OLD.placed_by, OLD.placed_at) THEN
        RAISE EXCEPTION 'cus_party_hold is append-only: only an ACTIVE hold may be released' USING ERRCODE = 'insufficient_privilege';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cus_party_hold_append_only BEFORE UPDATE OR DELETE ON cus_party_hold
    FOR EACH ROW EXECUTE FUNCTION cus_party_hold_guard();
ALTER TABLE cus_party_hold ENABLE ALWAYS TRIGGER cus_party_hold_append_only;

CREATE FUNCTION cus_control_change_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_OP = 'DELETE' THEN
        RAISE EXCEPTION 'cus_control_change is append-only: DELETE is refused' USING ERRCODE = 'insufficient_privilege';
    END IF;
    IF OLD.status <> 'PENDING'
       OR (NEW.tenant_id, NEW.change_id, NEW.case_id, NEW.case_version, NEW.party_id, NEW.action, NEW.reason, NEW.content_hash, NEW.maker_id, NEW.proposed_at)
          IS DISTINCT FROM (OLD.tenant_id, OLD.change_id, OLD.case_id, OLD.case_version, OLD.party_id, OLD.action, OLD.reason, OLD.content_hash, OLD.maker_id, OLD.proposed_at) THEN
        RAISE EXCEPTION 'cus_control_change is append-only: only the decision of a PENDING proposal may be written' USING ERRCODE = 'insufficient_privilege';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cus_control_change_append_only BEFORE UPDATE OR DELETE ON cus_control_change
    FOR EACH ROW EXECUTE FUNCTION cus_control_change_guard();
ALTER TABLE cus_control_change ENABLE ALWAYS TRIGGER cus_control_change_append_only;

-- 5b. The projection. What cus_party.restricted and cus_party.status must be, given the active holds and the lifecycle status.
CREATE FUNCTION cus_party_expected(p_tenant text, p_party text, p_lifecycle text, OUT o_restricted boolean, OUT o_status text)
LANGUAGE sql AS $$
    SELECT COALESCE(bool_or(kind IN ('RESTRICT', 'INTERIM')), false),
           CASE WHEN COALESCE(bool_or(kind = 'SUSPEND'), false) THEN 'SUSPENDED' ELSE p_lifecycle END
    FROM cus_party_hold WHERE tenant_id = p_tenant AND party_id = p_party AND status = 'ACTIVE'
$$;

-- A write to the flags that disagrees with the holds is refused (fail closed). A new party has no hold, so it starts unrestricted.
-- Writing status CLOSED or DECEASED is a lifecycle change and is carried into lifecycle_status.
CREATE FUNCTION cus_party_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    e record;
BEGIN
    IF NEW.status IN ('CLOSED', 'DECEASED') THEN
        NEW.lifecycle_status := NEW.status;
    END IF;
    IF TG_OP = 'INSERT' THEN
        IF NEW.restricted OR NEW.status = 'SUSPENDED' THEN
            RAISE EXCEPTION 'a new party cannot start restricted or suspended: place a hold instead' USING ERRCODE = 'check_violation';
        END IF;
        RETURN NEW;
    END IF;
    SELECT * INTO e FROM cus_party_expected(NEW.tenant_id, NEW.party_id, NEW.lifecycle_status);
    IF NEW.restricted IS DISTINCT FROM e.o_restricted OR NEW.status IS DISTINCT FROM e.o_status THEN
        RAISE EXCEPTION 'cus_party.restricted and status follow the active holds (expected restricted=%, status=%): place or release a hold instead',
            e.o_restricted, e.o_status USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER cus_party_guard BEFORE INSERT OR UPDATE OF restricted, status, lifecycle_status ON cus_party
    FOR EACH ROW EXECUTE FUNCTION cus_party_guard();
ALTER TABLE cus_party ENABLE ALWAYS TRIGGER cus_party_guard;

-- A hold change derives the flags (the party row is locked first, so two writers cannot compute from a stale view).
CREATE FUNCTION cus_party_hold_sync() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    life text;
    e    record;
BEGIN
    SELECT lifecycle_status INTO life FROM cus_party WHERE tenant_id = NEW.tenant_id AND party_id = NEW.party_id FOR UPDATE;
    SELECT * INTO e FROM cus_party_expected(NEW.tenant_id, NEW.party_id, life);
    UPDATE cus_party SET restricted = e.o_restricted, status = e.o_status
     WHERE tenant_id = NEW.tenant_id AND party_id = NEW.party_id AND (restricted, status) IS DISTINCT FROM (e.o_restricted, e.o_status);
    RETURN NULL;
END;
$$;
CREATE TRIGGER cus_party_hold_sync AFTER INSERT OR UPDATE ON cus_party_hold
    FOR EACH ROW EXECUTE FUNCTION cus_party_hold_sync();
ALTER TABLE cus_party_hold ENABLE ALWAYS TRIGGER cus_party_hold_sync;

-- Backstop at commit: whatever happened in the transaction, the flags equal the holds or the commit fails.
CREATE FUNCTION cus_party_hold_consistent() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    cur record;
    e   record;
BEGIN
    SELECT restricted, status, lifecycle_status INTO cur FROM cus_party WHERE tenant_id = NEW.tenant_id AND party_id = NEW.party_id;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'hold % has no party', NEW.hold_id USING ERRCODE = 'foreign_key_violation';
    END IF;
    SELECT * INTO e FROM cus_party_expected(NEW.tenant_id, NEW.party_id, cur.lifecycle_status);
    IF cur.restricted IS DISTINCT FROM e.o_restricted OR cur.status IS DISTINCT FROM e.o_status THEN
        RAISE EXCEPTION 'party % flags (restricted=%, status=%) disagree with its active holds (restricted=%, status=%)',
            NEW.party_id, cur.restricted, cur.status, e.o_restricted, e.o_status USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;
CREATE CONSTRAINT TRIGGER cus_party_hold_consistent AFTER INSERT OR UPDATE ON cus_party_hold
    DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION cus_party_hold_consistent();
ALTER TABLE cus_party_hold ENABLE ALWAYS TRIGGER cus_party_hold_consistent;

-- 6. The control audit: its own schema, owned by a role nobody logs in as, append-only by trigger and by grants (ADR-0012 decision 11).
-- prev_hash and hash are nullable until the hash chain ships (a later slice), so no rewrite is needed then.
-- No foreign keys on purpose: the history survives the deletion of a party.
CREATE SCHEMA IF NOT EXISTS customer_audit AUTHORIZATION customer_audit_owner;
SET LOCAL ROLE customer_audit_owner;

CREATE TABLE customer_audit.cus_control_audit (
    tenant_id       text NOT NULL,
    audit_id        text NOT NULL,
    actor           text NOT NULL,
    actor_type      text NOT NULL CHECK (actor_type IN ('OPERATOR', 'SYSTEM')),
    event           text NOT NULL,
    subject_type    text NOT NULL,
    subject_id      text NOT NULL,
    party_id        text,
    case_id         text,
    run_id          text,
    list_versions   jsonb,
    reason_code     text,
    reason          text,          -- the maker's reason, as proposed
    decision_reason text,          -- the checker's reason on a rejection or a refusal code
    content_hash    text,          -- the proposal's seal, so the audit proves what the maker proposed
    correlation_id  text,          -- the idempotency key of the request, or the run id of a system step
    at              timestamptz NOT NULL,
    before_state    jsonb,
    after_state     jsonb,
    prev_hash       text,
    hash            text,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX cus_control_audit_subject ON customer_audit.cus_control_audit (tenant_id, subject_type, subject_id, at);
CREATE INDEX cus_control_audit_party ON customer_audit.cus_control_audit (tenant_id, party_id, at);

CREATE FUNCTION customer_audit.cus_control_audit_refuse() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'cus_control_audit is append-only: % is refused', TG_OP USING ERRCODE = 'insufficient_privilege';
END;
$$;
CREATE TRIGGER cus_control_audit_no_change BEFORE UPDATE OR DELETE ON customer_audit.cus_control_audit
    FOR EACH ROW EXECUTE FUNCTION customer_audit.cus_control_audit_refuse();
CREATE TRIGGER cus_control_audit_no_truncate BEFORE TRUNCATE ON customer_audit.cus_control_audit
    FOR EACH STATEMENT EXECUTE FUNCTION customer_audit.cus_control_audit_refuse();
ALTER TABLE customer_audit.cus_control_audit ENABLE ALWAYS TRIGGER cus_control_audit_no_change;
ALTER TABLE customer_audit.cus_control_audit ENABLE ALWAYS TRIGGER cus_control_audit_no_truncate;
RESET ROLE;

-- 7. Grants, and an audit row for every LEGACY hold made above.
DO $$
DECLARE
    sch text := current_schema();
    rt  text := COALESCE(NULLIF('${runtime_role}', ''), session_user);
BEGIN
    -- the owner reads the holds only to write the LEGACY audit rows below
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO customer_audit_owner', sch);
    EXECUTE format('GRANT SELECT ON %I.cus_party_hold TO customer_audit_owner', sch);
    SET LOCAL ROLE customer_audit_owner;
    EXECUTE format($q$
        INSERT INTO customer_audit.cus_control_audit (tenant_id, audit_id, actor, actor_type, event, subject_type, subject_id, party_id,
                                                      reason_code, correlation_id, at, after_state)
        SELECT tenant_id, 'cau-legacy-' || hold_id, placed_by, 'SYSTEM', 'LEGACY_HOLD_PLACED', 'HOLD', hold_id, party_id,
               'MIGRATION_V8', 'migration-v8', now(), jsonb_build_object('holdId', hold_id, 'kind', kind, 'source', source_type)
        FROM %I.cus_party_hold WHERE source_type = 'LEGACY' AND placed_by = 'migration-v8'
        ON CONFLICT DO NOTHING
        $q$, sch);
    EXECUTE 'GRANT USAGE ON SCHEMA customer_audit TO customer_audit_reader';
    EXECUTE 'GRANT SELECT ON customer_audit.cus_control_audit TO customer_audit_reader';
    EXECUTE format('GRANT USAGE ON SCHEMA customer_audit TO %I', rt);
    EXECUTE format('GRANT SELECT, INSERT ON customer_audit.cus_control_audit TO %I', rt);
    RESET ROLE;

    -- the runtime role: DML on the customer schema, no DDL; holds, cases and proposals are never deleted
    EXECUTE format('GRANT USAGE ON SCHEMA %I TO %I', sch, rt);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA %I TO %I', sch, rt);
    EXECUTE format('GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA %I TO %I', sch, rt);
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO %I', sch, rt);
    EXECUTE format('ALTER DEFAULT PRIVILEGES IN SCHEMA %I GRANT USAGE, SELECT ON SEQUENCES TO %I', sch, rt);
    IF rt <> session_user THEN
        EXECUTE format('REVOKE DELETE ON %I.cus_party_hold, %I.cus_screening_case, %I.cus_control_change FROM %I', sch, sch, sch, rt);
        IF to_regclass(format('%I.flyway_schema_history', sch)) IS NOT NULL THEN
            EXECUTE format('REVOKE ALL ON %I.flyway_schema_history FROM %I', sch, rt);
        END IF;
    END IF;
END;
$$;
