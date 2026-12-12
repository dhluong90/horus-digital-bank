package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.MoneyLock;
import com.horus.bap.payments.domain.model.MoneyLockAudit;
import java.time.Duration;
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

    /** Writes the row unless the lock already has a row with the same action; a retry then adds no duplicate. @return true when written */
    boolean auditOnce(MoneyLockAudit row);

    /**
     * Cancels an unlock only while the wait has not elapsed by the <b>database</b> clock, so replicas with different clocks agree on
     * the boundary. Writes {@code kept} when the stored status is {@code UNLOCKING} and {@code unlockAt} is still ahead.
     *
     * @return false when the wait elapsed or another call changed the lock first
     */
    boolean cancelUnlockBeforeDue(MoneyLock kept);

    /**
     * Locks that are {@code UNLOCKING} with {@code unlockAt} reached by the database clock and not claimed by another replica, claimed
     * for {@code lease}. Rows of every tenant come back, each with its own tenant id; the caller acts on each in its own tenant.
     */
    List<MoneyLock> claimDue(Duration lease, int limit);

    /**
     * Locks the row ({@code SELECT ... FOR UPDATE}) and returns it only while it is still {@code UNLOCKING} and its wait has elapsed by
     * the database clock. Empty when a cancel or another release got there first. Call inside the transaction that audits the release.
     */
    Optional<MoneyLock> lockDueForRelease(String tenantId, String lockId);

    /**
     * {@code PLACING} locks older than {@code age} by the database clock and not claimed by another replica, claimed for {@code lease}.
     * Rows of every tenant come back, each with its own tenant id.
     */
    List<MoneyLock> claimStalePlacing(Duration age, Duration lease, int limit);
}
