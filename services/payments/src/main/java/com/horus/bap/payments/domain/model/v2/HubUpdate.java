package com.horus.bap.payments.domain.model.v2;

import java.time.Instant;

/**
 * One hub status for an order, from the acknowledgement, an event or a query. {@code holdConsumedByHub} is set only when
 * the order named a channel hold (#277). {@code returnReference} and {@code recallId} come only with a return (#320): the hub's
 * reference of the return, and our recall case when the return answers it.
 */
public record HubUpdate(HubStatus status, String hubReference, String reasonCode, String isoReasonCode, Instant statusAt,
                        Long hubSequence, Boolean holdConsumedByHub, String returnReference, String recallId) {

    public HubUpdate(HubStatus status, String hubReference, String reasonCode, String isoReasonCode, Instant statusAt, Long hubSequence,
                     Boolean holdConsumedByHub) {
        this(status, hubReference, reasonCode, isoReasonCode, statusAt, hubSequence, holdConsumedByHub, null, null);
    }
}
