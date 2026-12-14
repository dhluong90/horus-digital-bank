package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.CustomerLimitsUseCase;
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway;
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway.Changed;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.CustomerLimit;
import java.time.Instant;
import java.util.List;

/**
 * Passes the customer's limit calls to payments, which owns the limits, the bank maximum, the wait and the check of the step-up token.
 * The customer is always the caller. Whether a change is a raise is payments' decision, so the BFF forwards a token when the app has one;
 * a token submission, accepted or not, counts against the same per-customer limit as a payment's, so guessing tokens is bounded the same
 * way. A replay of the same Idempotency-Key does not.
 */
public class CustomerLimitsService implements CustomerLimitsUseCase {

    private final CustomerLimitsGateway payments;
    private final StepUpRateLimiter stepUpLimit;

    public CustomerLimitsService(CustomerLimitsGateway payments, StepUpRateLimiter stepUpLimit) {
        this.payments = payments;
        this.stepUpLimit = stepUpLimit;
    }

    @Override
    public List<CustomerLimit> list(String tenantId, String customerId) {
        return payments.list(tenantId, customerId);
    }

    @Override
    public Changed set(String tenantId, String customerId, String idempotencyKey, String limitType, Money limit, String stepUpToken) {
        if (stepUpToken == null || stepUpToken.isBlank()) {
            return payments.set(tenantId, customerId, idempotencyKey, limitType, limit, null);
        }
        long wait = stepUpLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "STEP_UP_RATE_LIMITED", "Too many confirmations. Wait a moment and try again.", (int) wait);
        }
        Instant counted = stepUpLimit.record(tenantId, customerId);
        Changed done = payments.set(tenantId, customerId, idempotencyKey, limitType, limit, stepUpToken);
        if (done.replayed()) {
            stepUpLimit.refund(tenantId, customerId, counted);
        }
        return done;
    }

    @Override
    public Changed cancelRaise(String tenantId, String customerId, String idempotencyKey, String limitType) {
        return payments.cancelRaise(tenantId, customerId, idempotencyKey, limitType);
    }
}
