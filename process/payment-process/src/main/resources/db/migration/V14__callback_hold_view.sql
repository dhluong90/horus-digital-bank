-- #304: the call-back hold of a payment as the process last saw it, so the case read shows the customer's hold screen (the time we will
-- call by, and the time the payment is cancelled if we have not reached them) without a call to payments. Payments owns the hold, its
-- score and its audit trail; this row holds no score, no signal and no threshold. Rewritten at each check of the hold.
-- Additive: rollback is DROP TABLE prc_callback_hold.
CREATE TABLE prc_callback_hold (
    tenant_id       text        NOT NULL,
    payment_id      text        NOT NULL,
    status          text        NOT NULL,
    call_back_by    timestamptz NOT NULL,
    hold_expires_at timestamptz NOT NULL,
    updated_at      timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, payment_id)
);
