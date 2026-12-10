package com.horus.bap.iam.domain.model;

import java.time.Instant;

/**
 * One audit fact about a step-up. It never holds the proof, the token or the binding facts.
 *
 * @param challengeId null when the call named no known challenge (for example an unknown token)
 * @param reason      why a check refused, for the audit trail only; the caller sees one generic code
 */
public record StepUpAudit(String tenantId, String auditId, String challengeId, String partyId, String action, String method,
                          Outcome outcome, String reason, String actor, String correlationId, Instant occurredAt) {

    public enum Outcome {
        ISSUED,
        VERIFIED,
        VERIFY_FAILED,
        LOCKED,
        EXPIRED,
        CONSUMED,
        CONSUME_REFUSED,
        CUSTOMER_LOCKED
    }
}
