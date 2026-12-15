package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.Optional;

/** Maps the channel form to the process command. No business rule lives here: every decision is taken in payment-process. */
public class PaymentsService implements PaymentsUseCase {

    private final PaymentProcess process;
    private final StepUpRateLimiter stepUpLimit;

    public PaymentsService(PaymentProcess process, StepUpRateLimiter stepUpLimit) {
        this.process = process;
        this.stepUpLimit = stepUpLimit;
    }

    @Override
    public Started send(String tenantId, String customerId, String idempotencyKey, Start command) {
        return process.start(tenantId, customerId, idempotencyKey, command);
    }

    @Override
    public Optional<PaymentStatus> status(String tenantId, String customerId, String paymentId) {
        return process.find(tenantId, customerId, paymentId);
    }

    @Override
    public void sendStepUp(String tenantId, String customerId, String idempotencyKey, String paymentId, String stepUpToken) {
        long wait = stepUpLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "STEP_UP_RATE_LIMITED", "Too many confirmations. Wait a moment and try again.", (int) wait);
        }
        process.sendStepUpToken(tenantId, customerId, idempotencyKey, paymentId, stepUpToken);
        stepUpLimit.record(tenantId, customerId);
    }

    @Override
    public void answerDuplicate(String tenantId, String customerId, String idempotencyKey, String paymentId, boolean confirmed) {
        process.answerDuplicate(tenantId, customerId, idempotencyKey, paymentId, confirmed);
    }
}
