-- Demo seed (tenant bank-a). Repeatable and idempotent (W17).

INSERT INTO iam_device_binding (tenant_id, party_id, device_id, device_label, status, activated_at) VALUES
  ('bank-a', 'C-1001', 'dev_01JD00000000000000000001', 'Satish iPhone',    'ACTIVE', now() - interval '30 days'),
  ('bank-a', 'C-1001', 'dev_01JD00000000000000000002', 'Satish New Phone', 'ACTIVE', now() - interval '2 hours'),
  ('bank-a', 'C-1002', 'dev_01JD00000000000000000003', 'Rohan Pixel',      'ACTIVE', now() - interval '14 days'),
  ('bank-a', 'C-1003', 'dev_01JD00000000000000000004', 'Mei Lin iPad',     'ACTIVE', now() - interval '45 days')
ON CONFLICT (tenant_id, party_id, device_id) DO UPDATE SET
  device_label = EXCLUDED.device_label,
  status       = EXCLUDED.status,
  activated_at = EXCLUDED.activated_at;
