-- #388: the relay reads unpublished outbox rows by seq (#385); a partial index keeps that read fast as published rows pile up.
-- Rollback: DROP INDEX pay_outbox_pending_seq;
CREATE INDEX pay_outbox_pending_seq ON pay_outbox (seq) WHERE published_at IS NULL;
