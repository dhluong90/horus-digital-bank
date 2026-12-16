package com.horus.bap.payments.domain.model;

import java.time.Instant;

/**
 * A customer's request to get a settled payment back (#319, D-113). The customer is the maker, an operator the checker; the two
 * are never the same identity. {@code evidence} is the customer's own words and is never put in an event or a log.
 */
public record Recall(String tenantId, String recallId, String paymentId, String partyId, String reason, String isoReason, String evidence,
                     Status status, String makerId, String checkerId, String decisionReason, String hubRecallId, String caseReference,
                     String refusalCode, Instant requestedAt, Instant decidedAt, Instant sentAt, Instant answeredAt) {

    public enum Status {
        REQUESTED, APPROVED, REJECTED, SENT, ACCEPTED, REFUSED;

        public boolean open() {
            return this == REQUESTED || this == APPROVED || this == SENT;
        }
    }

    public Recall withStatus(Status next) {
        return new Recall(tenantId, recallId, paymentId, partyId, reason, isoReason, evidence, next, makerId, checkerId, decisionReason,
                hubRecallId, caseReference, refusalCode, requestedAt, decidedAt, sentAt, answeredAt);
    }

    public Recall decided(Status next, String checker, String why, Instant at) {
        return new Recall(tenantId, recallId, paymentId, partyId, reason, isoReason, evidence, next, makerId, checker, why, hubRecallId,
                caseReference, refusalCode, requestedAt, at, sentAt, answeredAt);
    }

    public Recall sent(String hubId, Instant at) {
        return new Recall(tenantId, recallId, paymentId, partyId, reason, isoReason, evidence, Status.SENT, makerId, checkerId,
                decisionReason, hubId, caseReference, refusalCode, requestedAt, decidedAt, at, answeredAt);
    }

    public Recall answered(boolean accepted, String refusal, Instant at) {
        return new Recall(tenantId, recallId, paymentId, partyId, reason, isoReason, evidence, accepted ? Status.ACCEPTED : Status.REFUSED,
                makerId, checkerId, decisionReason, hubRecallId, caseReference, refusal, requestedAt, decidedAt, sentAt, at);
    }
}
