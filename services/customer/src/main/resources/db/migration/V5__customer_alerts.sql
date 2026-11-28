CREATE TABLE cus_alert (
    tenant_id                text NOT NULL,
    alert_id                 text NOT NULL,
    party_id                 text NOT NULL,
    channel                  text NOT NULL CHECK (channel IN ('PUSH', 'EMAIL', 'SMS', 'PUSH_AND_EMAIL')),
    event                    text,
    template                 text,
    message                  text NOT NULL,
    amount_minor             bigint,
    currency                 char(3),
    payee_name_masked        text,
    reference                text,
    status                   text NOT NULL CHECK (status IN ('SENT', 'FAILED')),
    provider_notification_id text,
    sent_at                  timestamptz,
    created_at               timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, alert_id)
);
CREATE INDEX cus_alert_party ON cus_alert (tenant_id, party_id, created_at);
