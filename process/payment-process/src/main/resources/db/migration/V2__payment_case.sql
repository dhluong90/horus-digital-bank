-- The payment case: what the customer asked for and where the process has got to. Engine tables (pre_*, rle_*) are the
-- engines' own and live in the same schema. Every key leads with tenant_id.
CREATE TABLE prc_payment_case (
    tenant_id           text   NOT NULL,
    payment_id          text   NOT NULL,
    customer_id         text   NOT NULL,
    payment_type        text   NOT NULL,
    debtor_account_id   text   NOT NULL,
    creditor_account_id text   NOT NULL,
    amount_minor        bigint NOT NULL CHECK (amount_minor > 0),
    currency            char(3) NOT NULL,
    remittance_info     text,
    end_to_end_id       text,
    uetr                text   NOT NULL,
    status              text   NOT NULL CHECK (status IN ('PENDING', 'COMPLETED', 'REJECTED')),
    reason_code         text,
    reason_message      text,
    limit_rule_set      text,
    limit_rule_version  int,
    limit_outcome       text,
    limit_rule_id       text,
    instance_id         text,
    hold_id             text,
    journal_id          text,
    created_at          timestamptz NOT NULL,
    completed_at        timestamptz,
    PRIMARY KEY (tenant_id, payment_id)
);
CREATE INDEX prc_payment_case_customer ON prc_payment_case (tenant_id, customer_id, created_at DESC);

CREATE TABLE prc_idempotency (
    tenant_id       text NOT NULL,
    operation       text NOT NULL,
    idem_key        text NOT NULL,
    request_hash    text NOT NULL,
    status          text NOT NULL,
    response_status int,
    response_body   text,
    claimed_at      timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, operation, idem_key)
);
