package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.MoneyLocksUseCase;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import com.horus.bap.paymentsbff.domain.model.MoneyLockAvailability;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

/**
 * Passes the customer's Money Lock calls to payments, which owns the lock, the audit and the check of the step-up token. The party is
 * always the caller. Unlocking is the one call that needs a step-up: it is refused here without one, and a token submission, accepted or not,
 * counts against the same per-customer limit as a payment's, so guessing tokens is bounded the same way. Cancelling an unlock needs none.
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
    public Page list(String tenantId, String customerId, int limit, String cursor) {
        int size = Math.min(Math.max(limit, 1), MAX_PAGE);
        int from = offset(cursor);
        List<MoneyLock> all = payments.list(tenantId, customerId);
        if (from >= all.size()) {
            return new Page(List.of(), null);
        }
        int to = Math.min(all.size(), from + size);
        return new Page(all.subList(from, to), to < all.size() ? encode(to) : null);
    }

    /** The cursor is an offset into the oldest-first list; a cursor that is not one of ours is refused as a 422. */
    private static int offset(String cursor) {
        if (cursor == null || cursor.isBlank()) {
            return 0;
        }
        try {
            String text = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            if (text.startsWith("o") && text.length() < 10) {
                int n = Integer.parseInt(text.substring(1));
                if (n >= 0) {
                    return n;
                }
            }
        } catch (IllegalArgumentException ignored) {
            // falls through to the refusal
        }
        throw new PaymentProcess.Refused(422, "VALIDATION_FAILED", "The page cursor is not valid. Start again from the first page.");
    }

    private static String encode(int offset) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(("o" + offset).getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public MoneyLock read(String tenantId, String customerId, String lockId) {
        return payments.read(tenantId, customerId, lockId);
    }

    @Override
    public MoneyLockAvailability availability(String tenantId, String customerId, String accountId) {
        return payments.availability(tenantId, customerId, accountId);
    }

    @Override
    public long unlockWaitHours(String tenantId, String customerId) {
        return payments.unlockWaitHours(tenantId, customerId);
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
        // Every attempt counts, the ones payments refuses and the replays included, so guessing tokens is bounded.
        stepUpLimit.record(tenantId, customerId);
        return payments.requestUnlock(tenantId, customerId, idempotencyKey, lockId, stepUpToken);
    }

    @Override
    public Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId) {
        return payments.cancelUnlock(tenantId, customerId, idempotencyKey, lockId);
    }
}
