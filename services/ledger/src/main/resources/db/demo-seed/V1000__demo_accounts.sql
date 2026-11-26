-- Demo seed (tenant bank-a). Loaded only when spring.flyway.locations includes classpath:db/demo-seed.
-- Core account ids match libs/adapter-sdk/mock-servers/core/seed.json.

INSERT INTO led_account (tenant_id, account_id, party_id, core_account_id, name, masked_number, currency) VALUES
  ('bank-a', 'acc_01JD00000000000000000000A1', 'C-1001', '100-200001-1', 'Alice Tan, Everyday', '••• 0001', 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000A2', 'C-1001', '100-200002-9', 'Alice Tan, Savings', '••• 0002', 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000R1', 'C-1002', '100-300001-5', 'Rohan Nair, Everyday', '••• 0001', 'SGD'),
  ('bank-a', 'acc_01JD00000000000000000000R2', 'C-1002', '100-300002-3', 'Rohan Nair, Savings', '••• 0002', 'SGD');
