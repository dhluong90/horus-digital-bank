package com.horus.bap.paymenthubacl.domain.model;

import java.time.Instant;

/** One recall request as the hub holds it. Status is REQUESTED, ACCEPTED or REJECTED. */
public record RecallView(String recallId, String endToEndId, String status, String isoReasonCode, Instant requestedAt,
                         Instant answeredAt) {
}
