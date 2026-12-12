package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import java.util.List;

/** The payments service: Money Lock. Called with this service's token and the customer named in a verified header. */
public interface MoneyLocksGateway {

    /** {@code replayed} is true when payments answered the first result of the same key again. */
    record Locked(MoneyLock lock, boolean replayed) {
    }

    Locked lock(String tenantId, String customerId, String idempotencyKey, String accountId, Money amount);

    List<MoneyLock> list(String tenantId, String customerId);

    Locked requestUnlock(String tenantId, String customerId, String idempotencyKey, String lockId, String stepUpToken);

    Locked cancelUnlock(String tenantId, String customerId, String idempotencyKey, String lockId);
}
