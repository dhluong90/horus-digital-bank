package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.domain.model.PaymentCase;

public interface PaymentUseCase {

    record StartPayment(String tenantId, String customerId, String customerToken, String paymentType, String debtorAccountId,
                        String creditorAccountId, Money amount, String remittanceInformation, String endToEndId) {
    }

    /** Records the case and starts the process. The stages then run on their own; the result is read with {@link #get}. */
    PaymentCase start(StartPayment command);

    /** A customer sees only their own cases; a caller without a customer (a service) sees every case of the tenant. */
    PaymentCase get(String tenantId, String customerId, String paymentId);
}
