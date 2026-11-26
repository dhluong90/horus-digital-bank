package com.horus.bap.paymentprocess.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * What the customer asked for and where the process has got to. PENDING moves once to COMPLETED or REJECTED; a finished
 * case never changes. The tenant and the customer come from the caller's token, never from the request.
 */
public record PaymentCase(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                          String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                          CaseStatus status, String reasonCode, String reasonMessage, LimitDecision limitDecision, String instanceId,
                          String holdId, String journalId, Instant createdAt, Instant completedAt) {

    public PaymentCase {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (debtorAccountId.equals(creditorAccountId)) {
            throw new IllegalArgumentException("debtor and creditor account are the same");
        }
    }

    public static PaymentCase open(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                   String creditorAccountId, Money amount, String remittanceInformation, String endToEndId,
                                   String uetr, Instant now) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.PENDING, null, null, null, null, null, null, now, null);
    }

    public boolean isFinished() {
        return status != CaseStatus.PENDING;
    }

    public PaymentCase completed(String holdId, String journalId, Instant now) {
        requirePending();
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.COMPLETED, null, null, limitDecision, instanceId, holdId,
                journalId, createdAt, now);
    }

    public PaymentCase rejected(String reasonCode, String reasonMessage, Instant now) {
        requirePending();
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.REJECTED, reasonCode, reasonMessage, limitDecision, instanceId,
                null, null, createdAt, now);
    }

    public PaymentCase withLimitDecision(LimitDecision decision) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, decision, instanceId, holdId, journalId,
                createdAt, completedAt);
    }

    private void requirePending() {
        if (isFinished()) {
            throw new IllegalStateException("payment " + paymentId + " is " + status);
        }
    }
}
