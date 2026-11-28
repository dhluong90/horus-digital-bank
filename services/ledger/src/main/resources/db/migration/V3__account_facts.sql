ALTER TABLE led_account
    ADD COLUMN status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'DORMANT', 'FROZEN', 'CLOSED')),
    ADD COLUMN product_code text NOT NULL DEFAULT 'EVERYDAY',
    ADD COLUMN restrictions text NOT NULL DEFAULT '';
