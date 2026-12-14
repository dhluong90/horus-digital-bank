package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import com.horus.bap.paymentsbff.domain.model.MoneyLockAvailability;
import java.util.List;

/** The signed-in customer locks part of their own money, asks to unlock it (with a step-up) and keeps it locked. */
public interface MoneyLocksUseCase {

    Locked lock(String tenantId, String customerId, String idempotencyKey, String accountId, Money amount);

    /** One page of the customer's active locks; {@code nextCursor} is null on the last page. */
    record Page(List<MoneyLock> locks, String nextCursor) {
    }

    /** @param limit 1 to {@link #MAX_PAGE}; @param cursor the previous page's {@code nextCursor}, or null for the first page */
    Page list(String tenantId, String customerId, int limit, String cursor);

    int MAX_PAGE = 20;

    MoneyLock read(String tenantId, String customerId, String lockId);

    MoneyLockAvailability availability(String tenantId, String customerId, String accountId);

    long unlockWaitHours(String tenantId, String customerId);

    /** Needs a step-up token; a missing one is refused here and payments is not called. */
    Locked requestUnlock(String tenantId, String customerId, String idempotencyKey, String lockId, String stepUpToken);

    /** No step-up: keeping the money locked is always allowed. */
    Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId);
}
