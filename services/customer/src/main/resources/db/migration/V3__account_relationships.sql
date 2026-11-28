CREATE TABLE cus_account_relationship (
    tenant_id         text NOT NULL,
    party_id          text NOT NULL,
    account_id        text NOT NULL,
    relationship_type text NOT NULL CHECK (relationship_type IN ('OWNER', 'JOINT_OWNER', 'AUTHORISED_SIGNATORY', 'POA')),
    mandate_type      text NOT NULL CHECK (mandate_type IN ('SINGLE', 'JOINT_EITHER', 'JOINT_ALL', 'VIEW_ONLY', 'NONE')),
    can_debit         boolean NOT NULL DEFAULT false,
    created_at        timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, party_id, account_id)
);
