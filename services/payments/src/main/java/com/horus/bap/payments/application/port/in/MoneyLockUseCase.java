package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.MoneyLock;
import java.util.List;

/** A customer's Money Lock (D-102, #306). The customer is the one the caller acts for, never taken from a body. */
public interface MoneyLockUseCase {

    /** A lock with the customer's available balance on its account: balance less the liens the core lists. */
    record View(MoneyLock lock, Money balance, Money available) {
    }

    /** What the customer can use on one of their own accounts: the balance and the balance less the active liens the core lists. */
    record Availability(String accountId, Money balance, Money available) {
    }

    MoneyLock lock(String tenantId, String customerId, String key, String accountId, Money amount, String correlationId);

    /** Active locks with balances. A lien the core released by itself is recorded as released and left out. */
    List<View> list(String tenantId, String customerId, String correlationId);

    /** The balance and available balance of the customer's own account, whether or not it has a lock. */
    Availability availability(String tenantId, String customerId, String accountId);

    /** One of the customer's locks in any status the customer can see, a released one included; no figures from the core. */
    MoneyLock read(String tenantId, String customerId, String lockId);

    /** How long an unlock waits after a proved request, from the bank profile. */
    java.time.Duration unlockWait();

    /** {@code stepUpToken} is spent here, once, with a binding rebuilt from the stored lock; it is never stored. */
    MoneyLock requestUnlock(String tenantId, String customerId, String key, String lockId, String stepUpToken, String correlationId);

    /** No step-up. Only while the wait runs. */
    MoneyLock cancelUnlock(String tenantId, String customerId, String lockId, String correlationId);

    /** The release job: frees every lock whose wait has elapsed, in its own tenant. @return how many were released */
    int releaseDue(int batch);

    /**
     * The sweeper: a lock stuck {@code PLACING} (the core did not answer) is checked against the core's liens, in its own tenant. The
     * lien is adopted (the lock becomes {@code LOCKED}) or, when the core has none, the lock is dropped, so no live lien stays hidden.
     *
     * @return how many stuck locks were settled
     */
    int reconcilePlacing(int batch);
}
