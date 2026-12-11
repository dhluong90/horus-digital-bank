-- #295: the party's NRIC/FIN, so a PayNow registration can be checked against the customer's own identity.
-- Additive and nullable. It is never returned by any endpoint; the ownership check answers yes or no.
-- Rollback: ALTER TABLE cus_party DROP COLUMN nric (no other object depends on it).
ALTER TABLE cus_party ADD COLUMN nric text;
