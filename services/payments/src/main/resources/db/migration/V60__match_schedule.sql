-- The daily match with the hub (#734): one row for each tenant and business day the timer owns, and one row for each tenant the timer has seen.
-- Several copies of the service share these rows; a claim takes a row with a lease, so the day is matched once. Additive.
-- Rollback: DROP TABLE pay_match_schedule, pay_match_timer (nothing depends on them; the runs stay in pay_match_run)
CREATE TABLE pay_match_timer (
    tenant_id  text        PRIMARY KEY,
    first_seen timestamptz NOT NULL
);

CREATE TABLE pay_match_schedule (
    tenant_id       text        NOT NULL,
    business_date   date        NOT NULL,
    due_at          timestamptz NOT NULL,
    state           text        NOT NULL CHECK (state IN ('PENDING', 'DONE', 'GAVE_UP')),
    attempts        int         NOT NULL DEFAULT 0,
    first_attempt_at timestamptz,
    next_attempt_at timestamptz NOT NULL,
    lease_until     timestamptz,
    run_id          text,
    last_reason     text,
    updated_at      timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, business_date)
);
CREATE INDEX pay_match_schedule_due ON pay_match_schedule (state, next_attempt_at);

-- A report that closed with no changed order keeps its last_change_at, so the closed report is a run of its own: the status joins the marker.
-- Rollback: DROP INDEX pay_match_run_revision_marker; CREATE UNIQUE INDEX pay_match_run_revision_marker ON pay_match_run (tenant_id, business_date, last_change_at, ours_fingerprint) NULLS NOT DISTINCT;
DROP INDEX pay_match_run_revision_marker;
CREATE UNIQUE INDEX pay_match_run_revision_marker ON pay_match_run (tenant_id, business_date, day_status, last_change_at, ours_fingerprint) NULLS NOT DISTINCT;
