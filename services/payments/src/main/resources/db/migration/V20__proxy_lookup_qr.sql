-- #293 scan to pay: what an SGQR payload fixed for the lookup made from it. Additive, all nullable: a lookup that did not come from
-- a QR has none of them. Rollback: ALTER TABLE pay_proxy_lookup DROP COLUMN qr_resolved_method, DROP COLUMN qr_merchant_name,
-- DROP COLUMN qr_currency, DROP COLUMN qr_amount_minor, DROP COLUMN qr_reference;
ALTER TABLE pay_proxy_lookup
    ADD COLUMN qr_resolved_method text,
    ADD COLUMN qr_merchant_name   text,
    ADD COLUMN qr_currency        char(3),
    ADD COLUMN qr_amount_minor    bigint CHECK (qr_amount_minor IS NULL OR qr_amount_minor > 0),
    ADD COLUMN qr_reference       text,
    ADD CONSTRAINT pay_proxy_lookup_qr_amount CHECK ((qr_currency IS NULL) = (qr_amount_minor IS NULL));
