package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.MoneyLocksUseCase;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import com.horus.bap.paymentsbff.domain.model.MoneyLockAvailability;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * Passes the customer's Money Lock calls to payments, which owns the lock, the audit and the check of the step-up token. The party is
 * always the caller. Unlocking is the one call that needs a step-up: it is refused here without one, and a token submission, accepted or not,
 * counts against the same per-customer limit as a payment's, so guessing tokens is bounded the same way. A replay of the same Idempotency-Key does not. Cancelling an unlock needs none.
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
        String scope = scope(tenantId, customerId);
        Key after = cursor == null || cursor.isBlank() ? null : decode(cursor, scope);
        List<MoneyLock> rest = payments.list(tenantId, customerId).stream()
                .sorted(ORDER)
                .filter(l -> after == null || ORDER.compare(l, after.lockedAt(), after.lockId()) > 0)
                .toList();
        if (rest.size() <= size) {
            return new Page(rest, null);
        }
        List<MoneyLock> page = rest.subList(0, size);
        return new Page(page, encode(page.get(size - 1), scope));
    }

    /** Oldest first, ties broken by the lock id: the same keyset (createdAt, id) the cursor carries. */
    private static final KeyOrder ORDER = new KeyOrder();

    private record Key(Instant lockedAt, String lockId) {
    }

    private static final class KeyOrder implements java.util.Comparator<MoneyLock> {
        @Override
        public int compare(MoneyLock a, MoneyLock b) {
            return compare(a, b.lockedAt(), b.lockId());
        }

        int compare(MoneyLock a, Instant lockedAt, String lockId) {
            int c = a.lockedAt().compareTo(lockedAt);
            return c != 0 ? c : a.lockId().compareTo(lockId);
        }
    }

    /**
     * The cursor names the last lock of the page, not a position, so a lock that is released or added between pages cannot make an item
     * be skipped or repeated. It carries a short digest of tenant and customer: a cursor made for someone else, or not made by us, is a 422.
     */
    private static Key decode(String cursor, String scope) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split("\\|", -1);
            if (parts.length == 4 && parts[0].equals("k1") && parts[3].equals(scope) && !parts[2].isBlank()) {
                return new Key(Instant.parse(parts[1]), parts[2]);
            }
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException ignored) {
            // falls through to the refusal
        }
        throw new PaymentProcess.Refused(422, "VALIDATION_FAILED", "The page cursor is not valid. Start again from the first page.");
    }

    private static String encode(MoneyLock last, String scope) {
        String text = "k1|" + last.lockedAt() + "|" + last.lockId() + "|" + scope;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String scope(String tenantId, String customerId) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest((tenantId + '\0' + customerId).getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 6);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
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
        // Every fresh attempt counts, the ones payments refuses included, so guessing tokens is bounded. A replay of a key payments
        // already answered tests no token and is given back.
        Instant counted = stepUpLimit.record(tenantId, customerId);
        Locked done = payments.requestUnlock(tenantId, customerId, idempotencyKey, lockId, stepUpToken);
        if (done.replayed()) {
            stepUpLimit.refund(tenantId, customerId, counted);
        }
        return done;
    }

    @Override
    public Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId) {
        return payments.cancelUnlock(tenantId, customerId, idempotencyKey, lockId);
    }
}
