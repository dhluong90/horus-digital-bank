-- Demo seed (tenant bank-a). Repeatable and idempotent (W91a).
-- Account ids match services/ledger/src/main/resources/db/seed/R__demo_seed.sql.

INSERT INTO cus_party (tenant_id, party_id, full_name, status, kyc_state, segment, restricted, channel, mobile, email) VALUES
  ('bank-a', 'C-1001', 'Satish Kumar',    'ACTIVE',    'CURRENT', 'PRESTIGE',   false, 'PWA', '+6591234567', 'satish@example.com'),
  ('bank-a', 'C-1002', 'Rohan Nair',      'ACTIVE',    'CURRENT', 'RETAIL',     false, 'PWA', '+6597654321', 'rohan@example.com'),
  ('bank-a', 'C-1003', 'Mei Lin Tan',     'ACTIVE',    'OVERDUE', 'RETAIL',     false, 'PWA', '+6598887777', 'meilin@example.com'),
  ('bank-a', 'C-1004', 'Restricted User', 'SUSPENDED', 'EXPIRED', 'BASIC_ONLY', true,  'PWA', '+6590000001', 'blocked@example.com')
ON CONFLICT (tenant_id, party_id) DO UPDATE SET
  full_name  = EXCLUDED.full_name,
  status     = EXCLUDED.status,
  kyc_state  = EXCLUDED.kyc_state,
  segment    = EXCLUDED.segment,
  restricted = EXCLUDED.restricted,
  channel    = EXCLUDED.channel,
  mobile     = EXCLUDED.mobile,
  email      = EXCLUDED.email;

INSERT INTO cus_account_relationship (tenant_id, party_id, account_id, relationship_type, mandate_type, can_debit) VALUES
  ('bank-a', 'C-1001', 'acc_01JD00000000000000000000A1', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1001', 'acc_01JD00000000000000000000A2', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1002', 'acc_01JD00000000000000000000R1', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1002', 'acc_01JD00000000000000000000R2', 'OWNER', 'SINGLE', true)
ON CONFLICT (tenant_id, party_id, account_id) DO UPDATE SET
  relationship_type = EXCLUDED.relationship_type,
  mandate_type      = EXCLUDED.mandate_type,
  can_debit         = EXCLUDED.can_debit;

INSERT INTO cus_payee (tenant_id, payee_id, party_id, name, account_id, bank_code, proxy_type, proxy_value, third_party, added_at) VALUES
  ('bank-a', 'pye_01JD0000000000000000000001', 'C-1001', 'Rohan Nair (Everyday)', 'acc_01JD00000000000000000000R1', 'HORUSSGSG', NULL, NULL, true, '2026-10-01T00:00:00Z'),
  ('bank-a', 'pye_01JD0000000000000000000002', 'C-1001', 'Satish Savings',        'acc_01JD00000000000000000000A2', 'HORUSSGSG', NULL, NULL, false, '2026-10-01T00:00:00Z'),
  ('bank-a', 'pye_01JD0000000000000000000003', 'C-1001', 'Tan Wei Ming (PayNow)', '7171-998877-01',               'DBSSSGSG', 'PAYNOW_MOBILE', '+6591112222', true, '2026-11-28T00:00:00Z'),
  ('bank-a', 'pye_01JD0000000000000000000004', 'C-1002', 'SP Services Ltd',       'SP-UTIL-001',                  'HORUSSGSG', NULL, NULL, true, '2026-09-15T00:00:00Z')
ON CONFLICT (tenant_id, payee_id) DO UPDATE SET
  party_id    = EXCLUDED.party_id,
  name        = EXCLUDED.name,
  account_id  = EXCLUDED.account_id,
  bank_code   = EXCLUDED.bank_code,
  proxy_type  = EXCLUDED.proxy_type,
  proxy_value = EXCLUDED.proxy_value,
  third_party = EXCLUDED.third_party,
  added_at    = EXCLUDED.added_at;
