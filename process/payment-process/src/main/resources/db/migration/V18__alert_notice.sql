-- Follow-up to #313, #314: which payments.alert.raised.v1 event already told the customer, so an event delivered twice sends one alert.
-- Forward-only and additive. Rollback: DROP TABLE prc_alert_notice (it holds only markers; the alert carries its own idempotency key downstream).
CREATE TABLE prc_alert_notice (
    tenant_id   text        NOT NULL,
    event_id    text        NOT NULL,
    alert_id    text        NOT NULL,
    kind        text        NOT NULL,
    notified_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, event_id)
);
