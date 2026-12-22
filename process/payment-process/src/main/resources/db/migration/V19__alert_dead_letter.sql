-- Hardening of the alert consumer (#313, #314): an alert event that cannot be told is parked here with a reason and no payload, never dropped.
-- tenant_id and event_id are 'unknown' when the event did not carry a valid one. Retention: an operator purges rows once handled (follow-up job).
-- Forward-only and additive. Rollback: DROP TABLE prc_alert_dead_letter (it holds only markers).
CREATE TABLE prc_alert_dead_letter (
    id        bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    tenant_id text        NOT NULL,
    event_id  text        NOT NULL,
    kind      text,
    reason    text        NOT NULL,
    parked_at timestamptz NOT NULL
);
CREATE INDEX prc_alert_dead_letter_tenant_idx ON prc_alert_dead_letter (tenant_id, parked_at);
