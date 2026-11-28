-- Demo seed (tenant bank-a). Repeatable and idempotent (W91c). Loaded only when spring.flyway.locations
-- includes classpath:db/seed; a production deployment leaves it out.
-- Core account ids match libs/adapter-sdk/mock-servers/core/seed.json.

INSERT INTO led_account (tenant_id, account_id, party_id, core_account_id, name, masked_number, currency, status, product_code, restrictions) VALUES
  ('bank-a', 'acc_01JD00000000000000000000A1', 'C-1001', '100-200001-1', 'Everyday', '0001', 'SGD', 'ACTIVE', 'EVERYDAY', ''),
  ('bank-a', 'acc_01JD00000000000000000000A2', 'C-1001', '100-200002-9', 'Savings',  '0002', 'SGD', 'ACTIVE', 'SAVINGS',  ''),
  ('bank-a', 'acc_01JD00000000000000000000R1', 'C-1002', '100-300001-5', 'Everyday', '0001', 'SGD', 'ACTIVE', 'EVERYDAY', ''),
  ('bank-a', 'acc_01JD00000000000000000000R2', 'C-1002', '100-300002-3', 'Savings',  '0002', 'SGD', 'ACTIVE', 'SAVINGS',  ''),
  ('bank-a', 'acc_01JD00000000000000000000M1', 'C-1003', '100-300003-1', 'Everyday', '0003', 'SGD', 'ACTIVE', 'EVERYDAY', ''),
  ('bank-a', 'acc_01JD00000000000000000000X1', 'C-1004', '100-300004-9', 'Everyday', '0004', 'SGD', 'FROZEN', 'EVERYDAY', 'LEGAL_HOLD')
ON CONFLICT (tenant_id, account_id) DO UPDATE SET
  party_id        = EXCLUDED.party_id,
  core_account_id = EXCLUDED.core_account_id,
  name            = EXCLUDED.name,
  masked_number   = EXCLUDED.masked_number,
  currency        = EXCLUDED.currency,
  status          = EXCLUDED.status,
  product_code    = EXCLUDED.product_code,
  restrictions    = EXCLUDED.restrictions;

INSERT INTO led_account_limit (tenant_id, account_id, daily_limit_minor, per_tx_limit_minor, currency) VALUES
  ('bank-a', 'acc_01JD00000000000000000000A1', 500000,  300000, 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000A2', 1000000, 500000, 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000R1', 300000,  200000, 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000R2', 300000,  200000, 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000M1', 100000,  50000,  'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000X1', 100000,  50000,  'SGD')
ON CONFLICT (tenant_id, account_id) DO UPDATE SET
  daily_limit_minor  = EXCLUDED.daily_limit_minor,
  per_tx_limit_minor = EXCLUDED.per_tx_limit_minor,
  currency           = EXCLUDED.currency;
