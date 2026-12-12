-- #301: what the customer was asked for when a payment waited in PENDING_AUTH: STEP_UP or SIGNING, and the generic reason code.
-- The row never holds the rule row that matched or any threshold; the decision log has that. Retention: every insert deletes rows older than payment-process.step-up.requirement-retention (default 90 days), as the vault tables do. Additive: nothing to roll back.
CREATE TABLE prc_step_up_requirement (
    tenant_id   text        NOT NULL,
    payment_id  text        NOT NULL,
    auth_kind   text        NOT NULL,
    reason_code text        NOT NULL,
    created_at  timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, payment_id)
);
CREATE INDEX prc_step_up_requirement_created ON prc_step_up_requirement (created_at);
