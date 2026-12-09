package com.horus.bap.paymenthubacl.domain.model;

import java.time.Instant;

/** The message-log row of one submission, keyed by tenant and payment id. */
public record Submission(String tenantId, String paymentId, String endToEndId, String uetr, ServiceLevel serviceLevel,
                         Instant validUntil, String requestHash, SubmissionState state, String hubReference,
                         String holdReference, HubStatus lastStatus, String correlationId) {

    /** True when nothing reached the hub for sure: refused by the ACL or the hub was not reachable. */
    public boolean nothingForwarded() {
        return state == SubmissionState.NOT_SENT || state == SubmissionState.REFUSED_VALID_UNTIL;
    }
}
