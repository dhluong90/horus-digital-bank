CREATE TABLE cus_payee (
    tenant_id   text NOT NULL,
    payee_id    text NOT NULL,
    party_id    text NOT NULL,
    name        text NOT NULL,
    account_id  text,
    bank_code   text,
    proxy_type  text,
    proxy_value text,
    third_party boolean NOT NULL DEFAULT true,
    added_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, payee_id)
);
CREATE INDEX cus_payee_party ON cus_payee (tenant_id, party_id, payee_id);
