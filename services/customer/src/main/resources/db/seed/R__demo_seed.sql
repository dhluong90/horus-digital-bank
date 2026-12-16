-- Demo seed (tenant bank-a). Repeatable and idempotent (W91a).
-- Account ids are the core's (#393): the same as acl.core.simulated.accounts in adapters/core-acl application.yml,
-- where each account's customerId is the party below.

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

-- C-1004 is restricted and suspended through LEGACY holds (ADR-0012): the flags are a projection of the hold ledger.
UPDATE cus_party SET lifecycle_status = 'ACTIVE' WHERE tenant_id = 'bank-a' AND party_id = 'C-1004';
INSERT INTO cus_party_hold (tenant_id, hold_id, party_id, kind, source_type, source_id, status, actor_type, placed_by, placed_at) VALUES
  ('bank-a', 'hld-legacy-restrict-C-1004', 'C-1004', 'RESTRICT', 'LEGACY', 'C-1004', 'ACTIVE', 'SYSTEM', 'seed', now()),
  ('bank-a', 'hld-legacy-suspend-C-1004',  'C-1004', 'SUSPEND',  'LEGACY', 'C-1004', 'ACTIVE', 'SYSTEM', 'seed', now())
ON CONFLICT DO NOTHING;

INSERT INTO cus_account_relationship (tenant_id, party_id, account_id, relationship_type, mandate_type, can_debit) VALUES
  ('bank-a', 'C-1001', '100-200001-1', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1001', '100-200002-9', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1002', '100-300001-5', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1002', '100-300002-3', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1003', '100-300003-1', 'OWNER', 'SINGLE', true),
  ('bank-a', 'C-1004', '100-300004-9', 'OWNER', 'SINGLE', true)
ON CONFLICT (tenant_id, party_id, account_id) DO UPDATE SET
  relationship_type = EXCLUDED.relationship_type,
  mandate_type      = EXCLUDED.mandate_type,
  can_debit         = EXCLUDED.can_debit;

INSERT INTO cus_payee (tenant_id, payee_id, party_id, name, account_id, bank_code, proxy_type, proxy_value, third_party, added_at, first_paid_at, target_key) VALUES
  ('bank-a', 'pye_01JD0000000000000000000001', 'C-1001', 'Rohan Nair (Everyday)', '100-300001-5', 'HORUSSGSG', NULL, NULL, true, '2026-10-01T00:00:00Z', '2026-10-02T00:00:00Z', 'HORUSSGSG:100-300001-5'),
  ('bank-a', 'pye_01JD0000000000000000000002', 'C-1001', 'Satish Savings',        '100-200002-9', 'HORUSSGSG', NULL, NULL, false, '2026-10-01T00:00:00Z', '2026-10-02T00:00:00Z', 'HORUSSGSG:100-200002-9'),
  ('bank-a', 'pye_01JD0000000000000000000003', 'C-1001', 'Tan Wei Ming (PayNow)', '7171-998877-01',               'DBSSSGSG', 'PAYNOW_MOBILE', '+6591112222', true, '2026-11-28T00:00:00Z', NULL, 'PAYNOW_MOBILE:+6591112222'),
  ('bank-a', 'pye_01JD0000000000000000000004', 'C-1002', 'SP Services Ltd',       'SP-UTIL-001',                  'HORUSSGSG', NULL, NULL, true, '2026-09-15T00:00:00Z', '2026-09-16T00:00:00Z', 'HORUSSGSG:SP-UTIL-001')
ON CONFLICT (tenant_id, payee_id) DO UPDATE SET
  party_id    = EXCLUDED.party_id,
  name        = EXCLUDED.name,
  account_id  = EXCLUDED.account_id,
  bank_code   = EXCLUDED.bank_code,
  proxy_type  = EXCLUDED.proxy_type,
  proxy_value = EXCLUDED.proxy_value,
  third_party = EXCLUDED.third_party,
  added_at    = EXCLUDED.added_at,
  first_paid_at = EXCLUDED.first_paid_at,
  target_key  = EXCLUDED.target_key;
