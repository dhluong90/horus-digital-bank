-- What the customer can really send after a refusal by a limit (#628): the least of every limit that applies, and the limit for one payment.
-- Forward-only and additive; both stay null when the figures could not be read. Rollback:
-- ALTER TABLE prc_payment_case DROP COLUMN limit_sendable_minor, DROP COLUMN limit_per_payment_minor (the refusal then shows no such figure).
ALTER TABLE prc_payment_case
    ADD COLUMN limit_sendable_minor    bigint,
    ADD COLUMN limit_per_payment_minor bigint;
