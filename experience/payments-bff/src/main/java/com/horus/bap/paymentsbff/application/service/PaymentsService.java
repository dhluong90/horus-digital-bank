package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.CustomerContacts;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.Optional;

/** Maps the channel form to the process command. No business rule lives here: every decision is taken in payment-process. */
public class PaymentsService implements PaymentsUseCase {

    private final PaymentProcess process;
    private final StepUpRateLimiter stepUpLimit;
    private final CustomerContacts contacts;
    private final PaymentsGateway payments;

    public PaymentsService(PaymentProcess process, StepUpRateLimiter stepUpLimit, CustomerContacts contacts, PaymentsGateway payments) {
        this.process = process;
        this.stepUpLimit = stepUpLimit;
        this.contacts = contacts;
        this.payments = payments;
    }

    @Override
    public Started send(String tenantId, String customerId, String idempotencyKey, Start command) {
        return process.start(tenantId, customerId, idempotencyKey, command);
    }

    @Override
    public PaymentProcess.RequestKeyRead requestKey(String tenantId, String customerId, String requestKey) {
        return process.readRequestKey(tenantId, customerId, requestKey);
    }

    @Override
    public Optional<PaymentStatus> status(String tenantId, String customerId, String paymentId) {
        Optional<PaymentStatus> found = process.find(tenantId, customerId, paymentId);
        // Who calls and on which number only matters while the payment is held (screen 25). The number is the customer's own, read for the
        // token's customer; if the customer service cannot answer, the hold still shows its time and the screen has no number line.
        // A settled payment carries the hub's reference, the one the customer quotes to the bank (#597); payments holds it on the order.
        return found.map(s -> s.status() == PaymentStatus.State.PENDING && s.hold() != null
                ? s.withHoldContact(contacts.find(tenantId, customerId).orElse(null)) : s)
                .map(s -> s.status() == PaymentStatus.State.COMPLETED && s.hubReference() == null
                        ? s.withHubReference(payments.hubReference(tenantId, customerId, paymentId).orElse(null)) : s);
    }

    @Override
    public com.horus.bap.paymentsbff.domain.model.PaymentsForCustomer held(String tenantId, String customerId) {
        return process.listHeld(tenantId, customerId);
    }

    @Override
    public void sendStepUp(String tenantId, String customerId, String idempotencyKey, String paymentId, String stepUpToken, String deviceId) {
        long wait = stepUpLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "STEP_UP_RATE_LIMITED", "Too many confirmations. Wait a moment and try again.", (int) wait);
        }
        process.sendStepUpToken(tenantId, customerId, idempotencyKey, paymentId, stepUpToken, deviceId);
        stepUpLimit.record(tenantId, customerId);
    }

    @Override
    public void answerDuplicate(String tenantId, String customerId, String idempotencyKey, String paymentId, boolean confirmed) {
        process.answerDuplicate(tenantId, customerId, idempotencyKey, paymentId, confirmed);
    }
}
