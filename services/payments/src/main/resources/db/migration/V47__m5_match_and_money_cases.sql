-- M5 match (#330, D-126, D-127) and the money case Payments Operations owns. Additive. Rollback: DROP TABLE pay_match_item,
-- pay_match_run, pay_money_case, pay_recon_audit. A match run changes no order, so dropping it loses evidence only; a money case already raised
-- has gone to its owner by its event.

-- One run per tenant, business day and report revision. last_change_at is the hub's revision marker: the same report gives the same run.
CREATE TABLE pay_match_run (
    tenant_id          text        NOT NULL,
    run_id             text        NOT NULL,
    business_date      date        NOT NULL,
    revision           integer     NOT NULL CHECK (revision > 0),
    day_status         text        NOT NULL CHECK (day_status IN ('OPEN', 'CLOSED_PROVISIONAL')),
    cut_off_at         timestamptz,
    last_change_at     timestamptz,
    snapshot_id        text,
    generated_at       timestamptz NOT NULL,
    our_count          integer     NOT NULL,
    hub_count          integer     NOT NULL,
    matched            integer     NOT NULL,
    mismatched         integer     NOT NULL,
    hub_only           integer     NOT NULL,
    ours_only_exceptions integer   NOT NULL,
    ours_only_pending  integer     NOT NULL,
    changed_after_close integer    NOT NULL DEFAULT 0,
    -- Our totals against the hub's declared totals, per status class and currency; the difference is signed (ours less the hub's).
    totals_agree       boolean     NOT NULL,
    difference_explained boolean   NOT NULL,
    settled_agrees     boolean     NOT NULL,
    hub_totals         jsonb       NOT NULL,
    our_totals         jsonb       NOT NULL,
    totals_difference  jsonb       NOT NULL,
    -- A hash of our side of the day: a repair applied after the first run gives a new revision even when the hub's report did not change.
    ours_fingerprint   text        NOT NULL,
    started_by         text        NOT NULL,
    created_at         timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, run_id),
    UNIQUE (tenant_id, business_date, revision)
);
-- The same report over the same orders of ours is never stored twice (a return at the hub has a later last_change_at; a repair of ours
-- changes the fingerprint).
CREATE UNIQUE INDEX pay_match_run_revision_marker ON pay_match_run (tenant_id, business_date, last_change_at, ours_fingerprint) NULLS NOT DISTINCT;
CREATE INDEX pay_match_run_day ON pay_match_run (tenant_id, business_date DESC, revision DESC);

CREATE TABLE pay_match_item (
    tenant_id       text        NOT NULL,
    item_id         text        NOT NULL,
    run_id          text        NOT NULL,
    outcome         text        NOT NULL CHECK (outcome IN ('MATCHED', 'MISMATCH', 'HUB_ONLY', 'OURS_ONLY')),
    payment_id      text,
    end_to_end_id   text,
    hub_reference   text,
    our_status      text,
    our_class       text,
    hub_status      text,
    hub_class       text,
    currency        char(3)     NOT NULL,
    amount_minor    bigint      NOT NULL,
    hub_currency    char(3),
    hub_amount_minor bigint,
    hub_status_at   timestamptz,
    classification  text,
    detail          text,
    repair_case_id  text,
    money_case_id   text,
    needs_work      boolean     NOT NULL,
    PRIMARY KEY (tenant_id, item_id)
);
CREATE INDEX pay_match_item_run ON pay_match_item (tenant_id, run_id, outcome, item_id);

-- A money case of D-127. Payments Operations owns it, with Finance for the suspense posting. Never an order, never a posting.
CREATE TABLE pay_money_case (
    tenant_id        text        NOT NULL,
    money_case_id    text        NOT NULL,
    source           text        NOT NULL CHECK (source IN ('REPAIR', 'MATCH')),
    source_ref       text        NOT NULL,
    payment_id       text,
    hub_reference    text,
    currency         char(3),
    amount_minor     bigint,
    owner            text        NOT NULL,
    finance_involved boolean     NOT NULL,
    due_at           timestamptz NOT NULL,
    security_raised  boolean     NOT NULL,
    note             text,
    raised_by        text        NOT NULL,
    raised_by_name   text        NOT NULL,
    created_at       timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, money_case_id)
);
-- One money case per source item: opening it twice returns the first.
CREATE UNIQUE INDEX pay_money_case_source ON pay_money_case (tenant_id, source, source_ref);
CREATE INDEX pay_money_case_created ON pay_money_case (tenant_id, created_at DESC, money_case_id DESC);

-- Who started a match run and who raised a money case, with the role (an auditor reads this beside pay_repair_audit). Append-only.
CREATE TABLE pay_recon_audit (
    tenant_id   text        NOT NULL,
    audit_id    text        NOT NULL,
    action      text        NOT NULL CHECK (action IN ('RUN_STARTED', 'MONEY_CASE_RAISED')),
    subject_id  text        NOT NULL,
    actor       text        NOT NULL,
    actor_name  text        NOT NULL,
    actor_role  text        NOT NULL,
    detail      text,
    at          timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX pay_recon_audit_subject ON pay_recon_audit (tenant_id, subject_id, at, audit_id);

CREATE FUNCTION pay_recon_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'pay_recon_audit is append-only';
END $$;

CREATE TRIGGER pay_recon_audit_no_change BEFORE UPDATE OR DELETE ON pay_recon_audit
    FOR EACH ROW EXECUTE FUNCTION pay_recon_audit_immutable();
CREATE TRIGGER pay_recon_audit_no_truncate BEFORE TRUNCATE ON pay_recon_audit
    FOR EACH STATEMENT EXECUTE FUNCTION pay_recon_audit_immutable();
