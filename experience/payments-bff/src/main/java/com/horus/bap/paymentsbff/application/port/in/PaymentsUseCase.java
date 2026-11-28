package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;

public interface PaymentsUseCase {

    Started send(String tenantId, String customerId, String idempotencyKey, String type, String fromAccountId, String toAccountId, Money amount, String reference);

    /** Empty when the payment does not exist or belongs to someone else. */
    java.util.Optional<PaymentStatus> status(String tenantId, String customerId, String paymentId);
}
