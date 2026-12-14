package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.MoneyLock;

/** Writes the Money Lock events to the outbox, in the same transaction as the state change. */
public interface MoneyLockEvents {

    void locked(MoneyLock lock, String correlationId);

    void unlockRequested(MoneyLock lock, String correlationId);

    void unlockCancelled(MoneyLock lock, String correlationId);

    /** @param releasedBy {@code WAIT_ELAPSED} or {@code CORE} */
    void released(MoneyLock lock, String releasedBy, String correlationId);
}
