package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;

public interface PaymentUseCase {

    /**
     * A payment request. The creditor is either {@code creditorAccountId} (an account of the payer at this bank) or
     * {@code creditorAccount} (an account at another bank); the payment type's creditor kind says which one it must be.
     */
    record StartPayment(String tenantId, String customerId, String paymentType, String debtorAccountId,
                        String creditorAccountId, OtherBankAccount creditorAccount, Money amount, String remittanceInformation,
                        String endToEndId) {
    }

    /** An account at another bank, as the customer typed it. The name is not checked with the other bank yet (#362). */
    record OtherBankAccount(String accountNumber, String bankCode, String name) {
    }

    /** Records the case and starts the process. The stages then run on their own; the result is read with {@link #get}. */
    PaymentCase start(StartPayment command);

    /** A customer sees only their own cases; a caller without a customer (a service) sees every case of the tenant. */
    PaymentCase get(String tenantId, String customerId, String paymentId);
}
