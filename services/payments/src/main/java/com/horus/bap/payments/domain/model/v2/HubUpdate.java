package com.horus.bap.payments.domain.model.v2;

import java.time.Instant;

/**
 * One hub status for an order, from the acknowledgement, an event or a query. {@code holdConsumedByHub} is set only when
 * the order named a channel hold (#277).
 */
public record HubUpdate(HubStatus status, String hubReference, String reasonCode, String isoReasonCode, Instant statusAt,
                        Long hubSequence, Boolean holdConsumedByHub) {
}
