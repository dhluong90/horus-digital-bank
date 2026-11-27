-- Demo seed (tenant bank-a). Repeatable and idempotent. Loaded only when spring.flyway.locations includes classpath:db/seed
-- (SPRING_FLYWAY_LOCATIONS in the demo stack); a production deployment leaves it out.
-- Balances live at the bank core: Satish Everyday S$5,000.00 and Savings S$10,000.00 in the core mock seed.
-- Core account ids match libs/adapter-sdk/mock-servers/core/seed.json.

INSERT INTO led_account (tenant_id, account_id, party_id, core_account_id, name, masked_number, currency) VALUES
  ('bank-a', 'acc_01JD00000000000000000000A1', 'C-1001', '100-200001-1', 'Everyday', '0001', 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000A2', 'C-1001', '100-200002-9', 'Savings', '0002', 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000R1', 'C-1002', '100-300001-5', 'Everyday', '0001', 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000R2', 'C-1002', '100-300002-3', 'Savings', '0002', 'SGD')
ON CONFLICT (tenant_id, account_id) DO NOTHING;
