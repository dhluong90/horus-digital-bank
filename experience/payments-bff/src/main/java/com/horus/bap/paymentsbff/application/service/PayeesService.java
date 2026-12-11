package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.PayeesUseCase;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory.NewPayee;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.application.port.out.PaymentsGateway;
import com.horus.bap.paymentsbff.domain.model.Payee;
import java.util.List;
import java.util.Optional;

/**
 * The caller's saved payees. A payee of another party is never returned, even when its id is guessed. Changes go to the customer
 * service, which owns the payee and spends the step-up; this service adds the name check for a proxy and a per-customer limit on
 * attempts, because every attempt carries a one-time token that an attacker would otherwise be free to guess.
 */
public class PayeesService implements PayeesUseCase {

    private final PayeeDirectory directory;
    private final PaymentsGateway payments;
    private final StepUpRateLimiter changeLimit;

    public PayeesService(PayeeDirectory directory, PaymentsGateway payments, StepUpRateLimiter changeLimit) {
        this.directory = directory;
        this.payments = payments;
        this.changeLimit = changeLimit;
    }

    @Override
    public List<Payee> list(String tenantId, String customerId) {
        return directory.list(tenantId, customerId).stream().filter(p -> customerId.equals(p.partyId())).toList();
    }

    @Override
    public Optional<Payee> find(String tenantId, String customerId, String payeeId) {
        return directory.find(tenantId, customerId, payeeId).filter(p -> customerId.equals(p.partyId()));
    }

    @Override
    public Payee add(String tenantId, String customerId, String idempotencyKey, String stepUpToken, NewPayee payee) {
        throttle(tenantId, customerId);
        if (payee.proxyType() != null && !payee.proxyType().isBlank()) {
            // The name check runs on the value being saved, here, so the payee cannot be saved from another number's check.
            payments.createLookup(tenantId, customerId, "payee-add:" + idempotencyKey, payee.proxyType(), payee.proxyValue(), null);
        }
        changeLimit.record(tenantId, customerId);
        return mine(customerId, directory.add(tenantId, customerId, idempotencyKey, stepUpToken, payee));
    }

    @Override
    public Payee rename(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String payeeId, String name) {
        throttle(tenantId, customerId);
        changeLimit.record(tenantId, customerId);
        return mine(customerId, directory.rename(tenantId, customerId, idempotencyKey, stepUpToken, payeeId, name));
    }

    @Override
    public Payee delete(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String payeeId) {
        throttle(tenantId, customerId);
        changeLimit.record(tenantId, customerId);
        return mine(customerId, directory.delete(tenantId, customerId, idempotencyKey, stepUpToken, payeeId));
    }

    private void throttle(String tenantId, String customerId) {
        long wait = changeLimit.retryAfterSeconds(tenantId, customerId);
        if (wait > 0) {
            throw new PaymentProcess.Refused(429, "RATE_LIMITED", "Too many changes to your payees. Wait a moment and try again.", (int) wait);
        }
    }

    /** Defence in depth: whatever the customer service answers, the app never sees a payee of someone else. */
    private static Payee mine(String customerId, Payee p) {
        if (!customerId.equals(p.partyId())) {
            throw new PaymentProcess.Refused(404, "PAYEE_NOT_FOUND", "There is no such payee in your list.", null);
        }
        return p;
    }
}
