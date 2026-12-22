-- #329: every rule decision of a payment, written in the step's own transaction and posted to payments after commit (D-022: payments cannot call up,
-- so the process reports). One row per decision_key; a row is sent, retried with a growing wait, or dead-lettered after the configured attempts.
-- Forward-only and additive. Rollback: DROP TABLE prc_rule_decision_outbox (the trace in payments keeps what was already sent).
CREATE TABLE prc_rule_decision_outbox (
    tenant_id        text        NOT NULL,
    decision_key     text        NOT NULL,
    payment_id       text        NOT NULL,
    stage            text        NOT NULL,
    rule_set         text        NOT NULL,
    rule_set_version integer     NOT NULL CHECK (rule_set_version > 0),
    rule_id          text,
    outcome          text        NOT NULL,
    summary          text,
    published_at     timestamptz,
    decided_at       timestamptz NOT NULL,
    status           text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'DEAD')),
    attempts         integer     NOT NULL DEFAULT 0,
    next_attempt_at  timestamptz NOT NULL,
    last_error       text,
    created_at       timestamptz NOT NULL,
    sent_at          timestamptz,
    PRIMARY KEY (tenant_id, payment_id, decision_key)
);
CREATE INDEX prc_rule_decision_outbox_due ON prc_rule_decision_outbox (next_attempt_at) WHERE status = 'PENDING';
CREATE INDEX prc_rule_decision_outbox_dead ON prc_rule_decision_outbox (tenant_id, created_at) WHERE status = 'DEAD';
