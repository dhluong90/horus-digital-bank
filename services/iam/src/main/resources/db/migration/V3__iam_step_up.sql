-- Customer step-up challenges and their audit trail (G5, #372). Every key and index leads with tenant_id (T-04).
-- Only hashes are kept: binding_hash is a keyed HMAC-SHA256 of the challenge id and the approved facts, token_hash the SHA-256 of the one-time token.
CREATE TABLE iam_step_up_challenge (
    tenant_id        text        NOT NULL,
    challenge_id     text        NOT NULL,
    party_id         text        NOT NULL,
    action           text        NOT NULL,
    method           text        NOT NULL,
    binding_hash     text        NOT NULL,
    verifier_state   text,
    status           text        NOT NULL CHECK (status IN ('PENDING', 'VERIFIED', 'CONSUMED', 'LOCKED', 'EXPIRED', 'REVOKED')),
    attempts         int         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    max_attempts     int         NOT NULL CHECK (max_attempts > 0),
    created_at       timestamptz NOT NULL,
    expires_at       timestamptz NOT NULL,
    verified_at      timestamptz,
    token_hash       text,
    token_expires_at timestamptz,
    consume_key      text,
    consumed_at      timestamptz,
    PRIMARY KEY (tenant_id, challenge_id)
);
CREATE UNIQUE INDEX iam_step_up_token ON iam_step_up_challenge (tenant_id, token_hash) WHERE token_hash IS NOT NULL;
CREATE INDEX iam_step_up_party_recent ON iam_step_up_challenge (tenant_id, party_id, created_at DESC);

-- Append-only: no proof, token or binding value is ever written here.
CREATE TABLE iam_step_up_audit (
    tenant_id      text        NOT NULL,
    audit_id       text        NOT NULL,
    challenge_id   text,
    party_id       text        NOT NULL,
    action         text        NOT NULL,
    method         text,
    outcome        text        NOT NULL CHECK (outcome IN ('ISSUED', 'VERIFIED', 'VERIFY_FAILED', 'LOCKED', 'EXPIRED', 'CONSUMED', 'CONSUME_REFUSED',
                                                         'CUSTOMER_LOCKED')),
    reason         text,
    actor          text,
    correlation_id text,
    occurred_at    timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, audit_id)
);
CREATE INDEX iam_step_up_audit_challenge ON iam_step_up_audit (tenant_id, challenge_id, occurred_at);

CREATE FUNCTION iam_step_up_audit_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'iam_step_up_audit is append-only';
END;
$$;
CREATE TRIGGER iam_step_up_audit_no_change BEFORE UPDATE OR DELETE ON iam_step_up_audit
    FOR EACH ROW EXECUTE FUNCTION iam_step_up_audit_immutable();
