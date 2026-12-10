-- Resolve-mode proxy lookups (#292): the hub's own reference for the resolved destination. Additive; nothing to roll back.
-- It stays in payments and goes only into the submission to the hub; no API response carries it.
ALTER TABLE pay_proxy_lookup ADD COLUMN hub_lookup_id text;
