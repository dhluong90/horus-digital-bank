-- M6 overseas (#336): the tracking steps of an overseas payment as a customer may see them (D-137): at most four, one per
-- place on the customer ladder (SENT 1, IN_PROGRESS 2, AT_INTERMEDIARY 3, CREDITED 4). A step never changes the order status.
-- The raw hub step stays in payment-hub-acl's message log and is never stored here. Additive.
-- Rollback: DROP TABLE pay_order_tracking;
CREATE TABLE pay_order_tracking (
    tenant_id      text        NOT NULL,
    payment_id     text        NOT NULL,
    sequence       smallint    NOT NULL CHECK (sequence BETWEEN 1 AND 4),
    step           text        NOT NULL,
    agent_bic      text,
    agent_name     text,
    tracked_at     timestamptz NOT NULL,
    hub_message_id text,
    received_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (tenant_id, payment_id, sequence)
);
