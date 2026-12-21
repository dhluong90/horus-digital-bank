-- M6 overseas (#334, #336). Additive. Rollback: DROP INDEX pay_order_xb_lookup_once; DROP INDEX pay_order_inflight_since;

-- One foreign proxy lookup backs one overseas order, as one PayNow lookup backs one domestic order (#292, V16).
CREATE UNIQUE INDEX pay_order_xb_lookup_once ON pay_order (tenant_id, (creditor->>'proxyLookupId'))
    WHERE creditor->>'kind' = 'OVERSEAS' AND creditor->>'proxyLookupId' IS NOT NULL;

-- The resolution-deadline sweep reads the few orders the hub accepted and has not finished. It sweeps every tenant, so this
-- index is deliberately not led by tenant_id; each claimed row still carries its tenant into every later call.
CREATE INDEX pay_order_inflight_since ON pay_order (service_level, submitted_at) WHERE status IN ('ROUTED', 'SENT');
