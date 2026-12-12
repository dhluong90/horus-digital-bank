package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.MoneyLock;
import com.horus.bap.payments.domain.model.MoneyLockAudit;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Money Locks in this service's database. Every read and write names the tenant; another customer's lock is "not found". */
public interface MoneyLockStore {

    /** @return false when the account already has a lock that is not released, or the lock id exists */
    boolean insert(MoneyLock lock);

    Optional<MoneyLock> find(String tenantId, String partyId, String lockId);

    /** The account's lock that is not released, if any, whoever owns it. */
    Optional<MoneyLock> openOnAccount(String tenantId, String accountId);

    /** Locks of the party that are {@code LOCKED} or {@code UNLOCKING}, oldest first. */
    List<MoneyLock> active(String tenantId, String partyId);

    /** Writes {@code lock} when the stored status is still {@code expected}; false when another call changed it first. */
    boolean update(MoneyLock lock, MoneyLock.Status expected);

    /** Removes a lock that never got its lien (the core refused). */
    void deletePlacing(String tenantId, String lockId);

    /** Spends an iam authorisation reference once; false when it was used before, for any lock, order or registration. */
    boolean useStepUp(String tenantId, String authorisationRef, String lockId, Instant at);

    void audit(MoneyLockAudit row);

    /**
     * Locks that are {@code UNLOCKING} with {@code unlockAt <= now} and not claimed by another replica, claimed for {@code leaseUntil}.
     * Rows of every tenant come back, each with its own tenant id; the caller acts on each in its own tenant.
     */
    List<MoneyLock> claimDue(Instant now, Instant leaseUntil, int limit);
}
