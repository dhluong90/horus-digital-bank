ALTER TABLE led_hold DROP CONSTRAINT IF EXISTS led_hold_status_check;
ALTER TABLE led_hold
    ADD COLUMN hold_key text,
    ADD COLUMN expires_at timestamptz,
    ADD CONSTRAINT led_hold_status_check CHECK (status IN ('PLACED', 'CAPTURED', 'RELEASED', 'EXPIRED'));
CREATE INDEX led_hold_key_idx ON led_hold (tenant_id, hold_key) WHERE hold_key IS NOT NULL;
CREATE INDEX led_hold_expiry_idx ON led_hold (tenant_id, status, expires_at) WHERE status = 'PLACED';
