package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;

public interface PaymentsUseCase {

    Started send(String tenantId, String customerId, String idempotencyKey, PaymentProcess.Start command);

    /** Empty when the payment does not exist or belongs to someone else. */
    java.util.Optional<PaymentStatus> status(String tenantId, String customerId, String paymentId);

    /** What became of the request key the app sent to start a payment; see {@code PaymentProcess.readRequestKey}. */
    com.horus.bap.paymentsbff.application.port.out.PaymentProcess.RequestKeyRead requestKey(String tenantId, String customerId, String requestKey);

    /** The customer's step-up token for a payment waiting in PENDING_AUTH; the server decided that step-up is needed. The device is
     * the one of the verified session, null when it names none. */
    void sendStepUp(String tenantId, String customerId, String idempotencyKey, String paymentId, String stepUpToken, String deviceId);

    /** The customer's answer to the repeat-payment warning of one of their own payments. */
    void answerDuplicate(String tenantId, String customerId, String idempotencyKey, String paymentId, boolean confirmed);

    /** The customer's own payments held for a call-back, newest first, for the Home banner and the Activity row. */
    com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer held(String tenantId, String customerId);
}
