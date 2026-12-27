-- #716: the check before sending sums what a customer reserved on one day under one limit type. Without this index it reads every
-- reservation of the tenant, and those rows are never deleted.
-- Built CONCURRENTLY and outside a transaction (see the .conf file next to this one), so payments go on while a filled table is indexed.
-- That needs spring.flyway.postgresql.transactional-lock=false (application.yml): Flyway's usual lock is a transaction the build waits for.
-- A build that was cut off leaves an invalid index behind, so the first statement removes it. How to start again: services/payments/README.md.
-- Rollback: DROP INDEX CONCURRENTLY pay_limit_reservation_count_idx; nothing else depends on it.
DROP INDEX CONCURRENTLY IF EXISTS pay_limit_reservation_count_idx;
CREATE INDEX CONCURRENTLY pay_limit_reservation_count_idx
    ON pay_limit_reservation (tenant_id, party_id, limit_type, business_date);
