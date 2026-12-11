-- #295: a keyed fingerprint of the party's NRIC/FIN, so a PayNow registration can be checked against the
-- customer's own identity without the bank storing the NRIC in the clear.
-- Value: lower-case hex of HMAC-SHA256(per-tenant key, upper-case trimmed NRIC). The key is configuration, never in the database.
-- Additive and nullable. Never returned by any endpoint; the ownership check answers yes or no.
-- Rollback: ALTER TABLE cus_party DROP COLUMN nric_hmac (no other object depends on it).
ALTER TABLE cus_party ADD COLUMN nric_hmac text;
