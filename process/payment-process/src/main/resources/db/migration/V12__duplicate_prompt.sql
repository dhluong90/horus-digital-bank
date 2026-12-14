-- #303: the repeat warning a payment waits on, and what the customer is shown of their own earlier payment (payee masked as D-099 says,
-- amount, time). WAITING until the customer answers or the time to answer passes; then CONFIRMED, DECLINED or EXPIRED.
-- The row never holds the window, a rule row or any threshold. Retention: every insert deletes rows older than
-- payment-process.duplicate.prompt-retention (default 90 days), as the vault tables do. Additive: rollback is DROP TABLE prc_duplicate_prompt.
CREATE TABLE prc_duplicate_prompt (
    tenant_id          text        NOT NULL,
    payment_id         text        NOT NULL,
    earlier_payment_id text        NOT NULL,
    payee_name_masked  text        NOT NULL,
    amount_minor       bigint      NOT NULL CHECK (amount_minor > 0),
    currency           char(3)     NOT NULL,
    earlier_created_at timestamptz NOT NULL,
    state              text        NOT NULL CHECK (state IN ('WAITING', 'CONFIRMED', 'DECLINED', 'EXPIRED')),
    created_at         timestamptz NOT NULL,
    answered_at        timestamptz,
    PRIMARY KEY (tenant_id, payment_id)
);
CREATE INDEX prc_duplicate_prompt_created ON prc_duplicate_prompt (created_at);
