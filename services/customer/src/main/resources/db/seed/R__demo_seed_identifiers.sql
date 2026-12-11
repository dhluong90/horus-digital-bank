-- Demo identity for the PayNow registration journey (#295): Satish's mobile is in R__demo_seed.sql, his NRIC is here.
UPDATE cus_party SET nric = 'S1234567D' WHERE tenant_id = 'bank-a' AND party_id = 'C-1001';
