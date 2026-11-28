CREATE TABLE led_tenant_policy (
    tenant_id   text PRIMARY KEY,
    time_zone   text NOT NULL DEFAULT 'Asia/Singapore',
    cob_open    boolean NOT NULL DEFAULT false,
    cob_start   time,
    cob_end     time,
    cob_policy  text NOT NULL DEFAULT 'REJECT' CHECK (cob_policy IN ('REJECT', 'STAND_IN'))
);
