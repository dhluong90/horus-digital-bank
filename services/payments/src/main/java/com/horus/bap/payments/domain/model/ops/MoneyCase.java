package com.horus.bap.payments.domain.model.ops;

import java.time.Instant;

/**
 * A case about money that is not where it should be (D-127). Payments Operations owns it, with Finance for the suspense posting; it
 * never creates an order and never posts money. {@code securityRaised} says it was also raised to Security and Fraud at once, as a
 * possible incident (an outbound payment the hub holds and we never sent).
 */
public record MoneyCase(String tenantId, String moneyCaseId, Source source, String sourceRef, String paymentId, String hubReference,
                        String currency, Long amountMinor, String owner, boolean financeInvolved, Instant dueAt, boolean securityRaised,
                        String note, String raisedBy, String raisedByName, Instant createdAt) {

    public enum Source { REPAIR, MATCH }
}
