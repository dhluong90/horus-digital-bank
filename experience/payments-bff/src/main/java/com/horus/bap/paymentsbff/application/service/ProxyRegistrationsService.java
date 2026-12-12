package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.ProxyRegistrationsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway.Registered;
import com.horus.bap.paymentsbff.domain.model.ProxyRegistration;
import java.time.Instant;
import java.util.List;

/**
 * Passes the customer's registration to payments, which checks the account, the number and the step-up and spends the token. Here
 * the party is always the caller, and a registration step-up token counts against the same per-customer limit as a payment's, so
 * guessing tokens is bounded the same way. A replay of the same Idempotency-Key does not.
 */
public class ProxyRegistrationsService implements ProxyRegistrationsUseCase {

    private final ProxyRegistrationsGateway payments;
    private final StepUpRateLimiter stepUpLimit;

    public ProxyRegistrationsService(ProxyRegistrationsGateway payments, StepUpRateLimiter stepUpLimit) {
        this.payments = payments;
        this.stepUpLimit = stepUpLimit;
    }

    @Override
    public Registered register(String tenantId, String customerId, String idempotencyKey, String proxyType, String proxyValue,
                               String accountId, String stepUpToken) {
        long wait = stepUpLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "STEP_UP_RATE_LIMITED", "Too many confirmations. Wait a moment and try again.", (int) wait);
        }
        // Every fresh attempt counts, the ones payments refuses included, so guessing tokens is bounded. A replay of a key payments
        // already answered tests no token and is given back.
        Instant counted = stepUpLimit.record(tenantId, customerId);
        Registered done = payments.register(tenantId, customerId, idempotencyKey, proxyType, proxyValue, accountId, stepUpToken);
        if (done.replayed()) {
            stepUpLimit.refund(tenantId, customerId, counted);
        }
        return done;
    }

    @Override
    public List<ProxyRegistration> list(String tenantId, String customerId) {
        return payments.list(tenantId, customerId);
    }

    @Override
    public void remove(String tenantId, String customerId, String idempotencyKey, String registrationId) {
        payments.remove(tenantId, customerId, idempotencyKey, registrationId);
    }
}
