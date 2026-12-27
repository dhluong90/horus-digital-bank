-- When the hold of a payment held for a check began and when it ends (#674, D-146). One additive table, so replicas on the previous
-- release keep working. The end is fixed here when the hold begins, by the database clock, so a later change of the setting does not
-- move it and every replica and payment-process read the same end. A payment held before this release has no row; the service then
-- counts from the order's last change, which was the hold.
-- Rollback: DROP TABLE pay_held_payment. The process then finds no end and waits for a decision; nothing else reads the table.
CREATE TABLE pay_held_payment (
    tenant_id  text        NOT NULL,
    payment_id text        NOT NULL,
    held_at    timestamptz NOT NULL,
    ends_at    timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, payment_id),
    CHECK (ends_at > held_at)
);
