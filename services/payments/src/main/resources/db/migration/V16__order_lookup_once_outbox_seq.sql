-- #292: one proxy lookup backs one payment order, so a name check cannot be reused by a second order of the same party.
-- Rollback: DROP INDEX pay_order_proxy_lookup_once;
CREATE UNIQUE INDEX pay_order_proxy_lookup_once ON pay_order (tenant_id, (creditor->>'proxyLookupId'))
    WHERE creditor->>'kind' = 'PROXY';

-- #385: the order outbox rows were written in. created_at is the transaction start and the ULID id is random within a
-- millisecond, so two events of one transaction had no write order. Additive. Rollback: ALTER TABLE pay_outbox DROP COLUMN seq;
ALTER TABLE pay_outbox ADD COLUMN seq bigint GENERATED ALWAYS AS IDENTITY;
