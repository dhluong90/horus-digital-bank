-- M6 overseas (#333): the firm FX quote the customer saw, kept so the order that confirms it can be checked without the hub.
-- A quote is bound to one customer, one debit account, one amount and one service level, and is used by one order (D-132, hub 1.3.0).
-- Additive. Rollback: DROP TABLE pay_fx_quote; (quotes live at most 180 seconds, so nothing is lost that cannot be asked again).
CREATE TABLE pay_fx_quote (
    tenant_id        text        NOT NULL,
    quote_id         text        NOT NULL,
    party_id         text        NOT NULL,
    debtor_account_id text       NOT NULL,
    service_level    text        NOT NULL,
    country          char(2)     NOT NULL,
    credit_currency  char(3)     NOT NULL,
    credit_minor     bigint      NOT NULL CHECK (credit_minor > 0),
    debit_currency   char(3)     NOT NULL,
    converted_minor  bigint      NOT NULL CHECK (converted_minor > 0),
    rate             text        NOT NULL,
    display_base     char(3),
    display_quote    char(3),
    display_rate     text,
    fee_options      jsonb       NOT NULL,
    quoted_at        timestamptz NOT NULL,
    expires_at       timestamptz NOT NULL,
    payment_id       text,
    bound_at         timestamptz,
    PRIMARY KEY (tenant_id, quote_id)
);
-- One order takes one quote, and an order has one quote.
CREATE UNIQUE INDEX pay_fx_quote_payment_once ON pay_fx_quote (tenant_id, payment_id) WHERE payment_id IS NOT NULL;
-- The open quotes of a customer (the per-customer ceiling) and the lapsed ones to purge.
CREATE INDEX pay_fx_quote_party_open ON pay_fx_quote (tenant_id, party_id, expires_at) WHERE payment_id IS NULL;
