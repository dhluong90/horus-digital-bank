package com.horus.bap.paymenthubacl.domain.model;

/**
 * The hub's status of an order, named after ISO 20022 pain.002 where one exists. The ACL relays every distinct status
 * it learns and never ranks them: ranking is the consumer's job, and {@code PDNG} is a temporary status that may be
 * followed by {@code ACCP}, {@code ACSP} or {@code ACSC} (review of #267).
 */
public enum HubStatus {
    ACTC("payment-hub.payment.acknowledged.v1"),
    ACCP("payment-hub.payment.accepted.v1"),
    PDNG("payment-hub.payment.pending.v1"),
    ACSP("payment-hub.payment.sent.v1"),
    ACSC("payment-hub.payment.settled.v1"),
    RJCT("payment-hub.payment.rejected.v1"),
    RETURNED("payment-hub.payment.returned.v1"),
    NOT_FOUND(null);

    private final String eventType;

    HubStatus(String eventType) {
        this.eventType = eventType;
    }

    /** The event type published for this status; none for {@link #NOT_FOUND}, which only a query answers. */
    public String eventType() {
        if (eventType == null) {
            throw new IllegalStateException("NOT_FOUND is never published");
        }
        return eventType;
    }

    /** Settled, rejected or returned. A return can still follow a settlement. */
    public boolean isFinal() {
        return this == ACSC || this == RJCT || this == RETURNED;
    }
}
