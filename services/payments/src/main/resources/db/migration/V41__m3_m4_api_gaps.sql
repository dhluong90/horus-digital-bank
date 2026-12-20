-- M3/M4 API gaps (#311, #312, #318 to #322, D-122, D-139).
-- Additive only. Rollback: ALTER TABLE pay_alert DROP COLUMN entry_reference; nothing else depends on it.

-- The core entry an alert is about (the hub reference of a credit, the return reference of a return, the hub reference of the
-- payment a recall asks back), so the app opens that entry from the alert. Null on alerts raised before this version.
ALTER TABLE pay_alert ADD COLUMN entry_reference text;

-- The customer's list of payments waiting for a later day (#311): their own SCHEDULED orders, soonest day first.
CREATE INDEX pay_order_scheduled_party ON pay_order (tenant_id, party_id, requested_execution_date, payment_id) WHERE status = 'SCHEDULED';
