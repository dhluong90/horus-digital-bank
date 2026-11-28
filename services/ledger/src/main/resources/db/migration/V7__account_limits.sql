CREATE TABLE led_account_limit (
    tenant_id          text   NOT NULL,
    account_id         text   NOT NULL,
    daily_limit_minor  bigint NOT NULL CHECK (daily_limit_minor > 0),
    per_tx_limit_minor bigint NOT NULL CHECK (per_tx_limit_minor > 0),
    currency           char(3) NOT NULL,
    PRIMARY KEY (tenant_id, account_id),
    FOREIGN KEY (tenant_id, account_id) REFERENCES led_account (tenant_id, account_id)
);
