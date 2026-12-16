-- GIRO direct debits (#313, #314). The hub owns the mandate, so no mandate row is kept here. This service keeps only what it
-- needs to show and to alert: the debits the hub advised (last debits under each mandate), the inbox of the hub's mandate
-- events, and the customer's cancel that the hub has not yet confirmed. Additive; rollback is DROP of the three tables below.
CREATE TABLE pay_mandate_debit (
    tenant_id     text        NOT NULL,
    debit_id      text        NOT NULL,
    mandate_id    text        NOT NULL,
    customer_id   text        NOT NULL,
    currency      text        NOT NULL,
    amount_minor  bigint      NOT NULL CHECK (amount_minor > 0),
    outcome       text        NOT NULL CHECK (outcome IN ('ACCEPTED', 'REFUSED')),
    reason_code   text,
    dispute_claim boolean     NOT NULL DEFAULT false,
    advised_at    timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, debit_id)
);

CREATE INDEX pay_mandate_debit_by_customer ON pay_mandate_debit (tenant_id, customer_id, mandate_id, advised_at DESC);

-- Inbox of payment-hub.mandate.* and payment-hub.debit.advised events: one row per event id.
CREATE TABLE pay_mandate_inbox (
    tenant_id   text        NOT NULL,
    event_id    text        NOT NULL,
    event_type  text        NOT NULL,
    mandate_id  text,
    received_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, event_id)
);

-- The customer asked to cancel and the hub's answer is not known yet; removed once the hub confirms or refuses.
CREATE TABLE pay_mandate_cancelling (
    tenant_id    text        NOT NULL,
    mandate_id   text        NOT NULL,
    customer_id  text        NOT NULL,
    requested_at timestamptz NOT NULL,
    PRIMARY KEY (tenant_id, mandate_id)
);
