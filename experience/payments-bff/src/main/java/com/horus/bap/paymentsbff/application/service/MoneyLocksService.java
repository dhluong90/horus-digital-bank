package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.MoneyLocksUseCase;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import java.util.List;

/**
 * Passes the customer's Money Lock calls to payments, which owns the lock, the audit and the check of the step-up token. The party is
 * always the caller. Unlocking is the one call that needs a step-up: it is refused here without one, and a token submission counts
 * against the same per-customer limit as a payment's, so guessing tokens is bounded the same way. Cancelling an unlock needs none.
 */
public class MoneyLocksService implements MoneyLocksUseCase {

    private final MoneyLocksGateway payments;
    private final StepUpRateLimiter stepUpLimit;

    public MoneyLocksService(MoneyLocksGateway payments, StepUpRateLimiter stepUpLimit) {
        this.payments = payments;
        this.stepUpLimit = stepUpLimit;
    }

    @Override
    public Locked lock(String tenantId, String customerId, String idempotencyKey, String accountId, Money amount) {
        return payments.lock(tenantId, customerId, idempotencyKey, accountId, amount);
    }

    @Override
    public List<MoneyLock> list(String tenantId, String customerId) {
        return payments.list(tenantId, customerId);
    }

    @Override
    public Locked requestUnlock(String tenantId, String customerId, String idempotencyKey, String lockId, String stepUpToken) {
        if (stepUpToken == null || stepUpToken.isBlank()) {
            throw new PaymentProcess.Refused(422, "STEP_UP_REQUIRED", "Confirm it's you first.");
        }
        long wait = stepUpLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "STEP_UP_RATE_LIMITED", "Too many confirmations. Wait a moment and try again.", (int) wait);
        }
        Locked done = payments.requestUnlock(tenantId, customerId, idempotencyKey, lockId, stepUpToken);
        if (!done.replayed()) {
            stepUpLimit.record(tenantId, customerId);
        }
        return done;
    }

    @Override
    public Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId) {
        return payments.cancelUnlock(tenantId, customerId, idempotencyKey, lockId);
    }
}
