-- The registered account name the hub returned for a resolved proxy. It is kept server-side only, to screen the payee;
-- the customer only ever sees payee_name_masked. Additive and nullable: a lookup made before this column has none and fails closed.
ALTER TABLE pay_proxy_lookup ADD COLUMN payee_name_registered text;
