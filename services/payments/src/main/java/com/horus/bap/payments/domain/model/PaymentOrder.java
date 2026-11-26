package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The lifecycle record of one payment. CREATED moves once to COMPLETED or REJECTED; a finished order never changes.
 * The business date is fixed at creation and decides which day's limit the order counts toward.
 */
public record PaymentOrder(String tenantId, String paymentId, String paymentType, String partyId, String debtorAccountId,
                           String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                           OrderStatus status, LocalDate businessDate, String holdId, String journalId, String reasonCode,
                           String reasonMessage, Instant createdAt, Instant completedAt) {

    public PaymentOrder {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (debtorAccountId.equals(creditorAccountId)) {
            throw new IllegalArgumentException("debtor and creditor account are the same");
        }
    }

    public static PaymentOrder create(String tenantId, String paymentId, String paymentType, String partyId, String debtorAccountId,
                                      String creditorAccountId, Money amount, String remittanceInformation, String endToEndId,
                                      String uetr, LocalDate businessDate, Instant now) {
        return new PaymentOrder(tenantId, paymentId, paymentType, partyId, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, OrderStatus.CREATED, businessDate, null, null, null, null, now, null);
    }

    public PaymentOrder completed(String holdId, String journalId, Instant now) {
        requireCreated();
        return new PaymentOrder(tenantId, paymentId, paymentType, partyId, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, OrderStatus.COMPLETED, businessDate, holdId, journalId, null, null, createdAt, now);
    }

    public PaymentOrder rejected(String reasonCode, String reasonMessage, Instant now) {
        requireCreated();
        return new PaymentOrder(tenantId, paymentId, paymentType, partyId, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, OrderStatus.REJECTED, businessDate, null, null, reasonCode, reasonMessage,
                createdAt, now);
    }

    private void requireCreated() {
        if (status != OrderStatus.CREATED) {
            throw new IllegalStateException("order " + paymentId + " is " + status);
        }
    }
}
