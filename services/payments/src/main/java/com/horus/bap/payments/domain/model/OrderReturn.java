package com.horus.bap.payments.domain.model;

import java.time.Instant;

/**
 * A hub return of one order (#320). HELD while the order is not yet SETTLED, APPLIED once it is RETURNED. One per order: a second
 * return event of the same order changes nothing.
 */
public record OrderReturn(String tenantId, String paymentId, String eventId, State state, String hubReference, String returnReference,
                          String recallId, String reasonCode, String isoReasonCode, Long hubSequence, Instant statusAt, Instant heldAt,
                          Instant appliedAt) {

    public enum State { HELD, APPLIED }
}
