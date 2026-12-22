package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.DirectDebitsUseCase;
import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway;
import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway.Done;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.DirectDebit;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Amount;
import java.time.Instant;
import java.util.List;

/**
 * Passes the customer's answers to payments, which reads the direct debit from the hub, checks the limit and the step-up and spends
 * the token. The customer is always the caller. A step-up token counts against the same per-customer limit as a payment's, so
 * guessing tokens is bounded the same way; a replay of a key payments already answered does not count. Lowering a limit and
 * rejecting carry no token and are not counted.
 */
public class DirectDebitsService implements DirectDebitsUseCase {

    private final DirectDebitsGateway payments;
    private final StepUpRateLimiter stepUpLimit;

    public DirectDebitsService(DirectDebitsGateway payments, StepUpRateLimiter stepUpLimit) {
        this.payments = payments;
        this.stepUpLimit = stepUpLimit;
    }

    @Override
    public List<DirectDebit> list(String tenantId, String customerId) {
        return payments.list(tenantId, customerId);
    }

    @Override
    public DirectDebit get(String tenantId, String customerId, String mandateId) {
        return payments.get(tenantId, customerId, mandateId);
    }

    @Override
    public Done approve(String tenantId, String customerId, String key, String mandateId, Amount limit, String stepUpToken) {
        return counted(tenantId, customerId, stepUpToken, () -> payments.approve(tenantId, customerId, key, mandateId, limit, stepUpToken));
    }

    @Override
    public Done reject(String tenantId, String customerId, String key, String mandateId) {
        return payments.reject(tenantId, customerId, key, mandateId);
    }

    @Override
    public Done setLimit(String tenantId, String customerId, String key, String mandateId, Amount limit, String stepUpToken) {
        return counted(tenantId, customerId, stepUpToken, () -> payments.setLimit(tenantId, customerId, key, mandateId, limit, stepUpToken));
    }

    @Override
    public Done cancel(String tenantId, String customerId, String key, String mandateId, String stepUpToken) {
        return counted(tenantId, customerId, stepUpToken, () -> payments.cancel(tenantId, customerId, key, mandateId, stepUpToken));
    }

    private Done counted(String tenantId, String customerId, String stepUpToken, java.util.function.Supplier<Done> call) {
        if (stepUpToken == null || stepUpToken.isBlank()) {
            return call.get();
        }
        long wait = stepUpLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "STEP_UP_RATE_LIMITED", "Too many confirmations. Wait a moment and try again.", (int) wait);
        }
        // Every fresh attempt counts, the ones payments refuses included, so guessing tokens is bounded.
        Instant counted = stepUpLimit.record(tenantId, customerId);
        Done done = call.get();
        if (done.replayed()) {
            stepUpLimit.refund(tenantId, customerId, counted);
        }
        return done;
    }
}
