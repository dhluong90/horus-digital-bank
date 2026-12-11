-- #409: the customer's one-time step-up token waits here between the BFF route and the sign step, so it is never a process
-- variable or a job input (the engine keeps both). The row is deleted when payments has answered the sign; expires_at bounds
-- a row an interrupted instance leaves behind, and every insert removes the expired ones. Additive: nothing to roll back.
CREATE TABLE prc_step_up_token (
    tenant_id  text        NOT NULL,
    token_ref  text        NOT NULL,
    payment_id text        NOT NULL,
    token      text        NOT NULL,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, token_ref)
);
CREATE INDEX prc_step_up_token_expiry ON prc_step_up_token (expires_at);
