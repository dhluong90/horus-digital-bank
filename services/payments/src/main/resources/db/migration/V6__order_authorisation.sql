ALTER TABLE pay_order
    ADD COLUMN IF NOT EXISTS authorised_at     timestamptz,
    ADD COLUMN IF NOT EXISTS authorisation_ref text,
    ADD COLUMN IF NOT EXISTS auth_method       text;
