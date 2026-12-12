package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import java.util.List;

/** The signed-in customer locks part of their own money, asks to unlock it (with a step-up) and keeps it locked. */
public interface MoneyLocksUseCase {

    Locked lock(String tenantId, String customerId, String idempotencyKey, String accountId, Money amount);

    List<MoneyLock> list(String tenantId, String customerId);

    /** Needs a step-up token; a missing one is refused here and payments is not called. */
    Locked requestUnlock(String tenantId, String customerId, String idempotencyKey, String lockId, String stepUpToken);

    /** No step-up: keeping the money locked is always allowed. */
    Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId);
}
