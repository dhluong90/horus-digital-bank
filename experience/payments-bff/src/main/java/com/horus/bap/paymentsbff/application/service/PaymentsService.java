package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.Optional;

/** Maps the channel form to the process command. No business rule lives here: every decision is taken in payment-process. */
public class PaymentsService implements PaymentsUseCase {

    private final PaymentProcess process;

    public PaymentsService(PaymentProcess process) {
        this.process = process;
    }

    @Override
    public Started send(String tenantId, String customerId, String idempotencyKey, String type, String fromAccountId, String toAccountId, Money amount,
                        String reference) {
        return process.start(tenantId, customerId, idempotencyKey, new Start(type, fromAccountId, toAccountId, amount, reference));
    }

    @Override
    public Optional<PaymentStatus> status(String tenantId, String customerId, String paymentId) {
        return process.find(tenantId, customerId, paymentId);
    }
}
