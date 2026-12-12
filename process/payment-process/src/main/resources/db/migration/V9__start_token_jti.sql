-- #455: a payment is started with a token the BFF exchanged for the customer's (RFC 8693, ADR-0011). Each such token carries a
-- jti that may be used once: the row below is the single-use mark. expires_at is the token's own expiry plus a skew, so a row is
-- needed only while the token could still be accepted; every insert removes the expired ones. Additive: nothing to roll back.
CREATE TABLE prc_start_token_jti (
    tenant_id  text        NOT NULL,
    jti        text        NOT NULL,
    expires_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, jti)
);
CREATE INDEX prc_start_token_jti_expiry ON prc_start_token_jti (expires_at);

-- Every refusal of a start token is kept (never the token itself): the reason, the calling client and the customer named by the
-- token. tenant_id is '-' when the token named none. Append-only: a trigger refuses update and delete.
CREATE TABLE prc_start_token_refusal (
    id          bigserial   PRIMARY KEY,
    tenant_id   text        NOT NULL,
    occurred_at timestamptz NOT NULL DEFAULT now(),
    reason      text        NOT NULL,
    azp         text,
    customer_id text,
    jti         text
);
CREATE INDEX prc_start_token_refusal_tenant ON prc_start_token_refusal (tenant_id, occurred_at);

CREATE FUNCTION prc_start_token_refusal_append_only() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'prc_start_token_refusal is append-only';
END $$;
CREATE TRIGGER prc_start_token_refusal_no_change BEFORE UPDATE OR DELETE ON prc_start_token_refusal
    FOR EACH ROW EXECUTE FUNCTION prc_start_token_refusal_append_only();
