package com.horus.bap.paymenthubacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.time.LocalDate;

/**
 * The canonical payment instruction (pain.001 semantics) handed to a hub backend. {@code fxQuoteId} is the firm quote an
 * overseas payment was confirmed on (#352); {@code chargeBearer} is DEBT, CRED or SHAR (SWIFT only, SHAR when absent);
 * {@code customerId} is the debtor's party id, which the quote is bound to together with the debit account.
 */
public record PaymentInstruction(String paymentId, String endToEndId, String uetr, ServiceLevel serviceLevel, Money amount,
                                 LocalDate requestedExecutionDate, Instant validUntil, String debtorAccountId, String debtorName,
                                 Creditor creditor, String remittanceInformation, String purposeCode,
                                 String holdReference, String fxQuoteId, String chargeBearer, String customerId) {

    /** An instruction that names no customer; it cannot use an FX quote, which is bound to a customer. */
    public PaymentInstruction(String paymentId, String endToEndId, String uetr, ServiceLevel serviceLevel, Money amount,
                              LocalDate requestedExecutionDate, Instant validUntil, String debtorAccountId, String debtorName,
                              Creditor creditor, String remittanceInformation, String purposeCode,
                              String holdReference, String fxQuoteId, String chargeBearer) {
        this(paymentId, endToEndId, uetr, serviceLevel, amount, requestedExecutionDate, validUntil, debtorAccountId, debtorName,
                creditor, remittanceInformation, purposeCode, holdReference, fxQuoteId, chargeBearer, null);
    }

    /** An instruction with no FX quote and no charge-bearer choice, which is every domestic payment. */
    public PaymentInstruction(String paymentId, String endToEndId, String uetr, ServiceLevel serviceLevel, Money amount,
                              LocalDate requestedExecutionDate, Instant validUntil, String debtorAccountId, String debtorName,
                              Creditor creditor, String remittanceInformation, String purposeCode, String holdReference) {
        this(paymentId, endToEndId, uetr, serviceLevel, amount, requestedExecutionDate, validUntil, debtorAccountId, debtorName,
                creditor, remittanceInformation, purposeCode, holdReference, null, null);
    }

    /** Exactly one way to reach the creditor, chosen by {@code kind} (ACCOUNT, PROXY, IBAN). */
    public record Creditor(String kind, String accountId, String bankCode, String iban, String bic, String proxyLookupId,
                           String name) {
    }

    /** An overseas service level converts currency and so must name a firm quote (D-132, #352). */
    public boolean overseas() {
        return serviceLevel == ServiceLevel.SWIFT || serviceLevel == ServiceLevel.XB_PAYNOW;
    }

    public boolean expiredAt(Instant now) {
        return !now.isBefore(validUntil);
    }
}
