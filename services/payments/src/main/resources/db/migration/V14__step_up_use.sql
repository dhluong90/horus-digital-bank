-- #381: a customer step-up signs one payment order once. The reference iam answers on consumeStepUp (the challenge id) is
-- recorded here in the same transaction as the signature; a second use, for this or any other order, is refused.
-- Additive table; rollback is DROP TABLE pay_step_up_use (no other object depends on it).
CREATE TABLE pay_step_up_use (
    tenant_id         text        NOT NULL,
    authorisation_ref text        NOT NULL,
    payment_id        text        NOT NULL,
    used_at           timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, authorisation_ref)
);

CREATE INDEX pay_step_up_use_payment ON pay_step_up_use (tenant_id, payment_id);
