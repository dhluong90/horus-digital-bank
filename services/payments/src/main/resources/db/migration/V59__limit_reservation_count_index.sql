-- #716: the check before sending sums what a customer reserved on one day under one limit type. Without this index it reads every
-- reservation of the tenant, and those rows are never deleted. Writes to the table wait while the index is built.
-- Rollback: DROP INDEX pay_limit_reservation_count_idx; nothing else depends on it.
CREATE INDEX pay_limit_reservation_count_idx
    ON pay_limit_reservation (tenant_id, party_id, limit_type, business_date);
