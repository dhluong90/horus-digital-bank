package com.horus.bap.paymenthubacl.domain.model;

import java.time.Instant;

/** The scheme's camt.029 answer to a recall request, as the hub reports it. */
public record RecallAnswer(String hubMessageId, String endToEndId, String recallId, boolean accepted, String isoReasonCode,
                           Instant answeredAt) {
}
