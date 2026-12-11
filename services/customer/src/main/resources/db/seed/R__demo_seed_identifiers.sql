-- Demo identity for the PayNow registration journey (#295): Satish's mobile is in R__demo_seed.sql.
-- His NRIC is held only as an HMAC-SHA256 fingerprint made with the demo key "demo-nric-key-bank-a-NOT-A-SECRET"
-- (deploy/compose.yml sets that key for bank-a; a bank deployment supplies its own and re-derives the values).
UPDATE cus_party SET nric_hmac = 'cc6199a2641371fc94f1709fc37708f82056c154856faca5da304579de3aee0e'
 WHERE tenant_id = 'bank-a' AND party_id = 'C-1001';
