package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * A customer's voluntary lock on part of their own money, held as a lien in the bank's core (D-102, #306). The state moves only
 * through the methods below, so the rules live in one place:
 * <ul>
 *   <li>{@code PLACING}: the row exists and the lien is being placed in the core; the customer does not see it yet.</li>
 *   <li>{@code LOCKED}: the lien is active. Locking applies at once.</li>
 *   <li>{@code UNLOCKING}: the customer proved a step-up and the wait runs until {@code unlockAt}; the lien is still active.</li>
 *   <li>{@code RELEASED}: the core lien is released.</li>
 * </ul>
 * A release is allowed only for an {@code UNLOCKING} lock that carries the step-up proof recorded when the unlock was requested
 * and whose wait has elapsed: the core releases on the caller's word, so this is the only check there is.
 *
 * @param coreLienId        the core's id of the lien; null while {@code PLACING}
 * @param unlockAuthRef     the iam challenge id that approved the unlock; null unless {@code UNLOCKING}
 * @param unlockAuthMethod  how the customer proved it (for example PASSKEY); null unless {@code UNLOCKING}
 */
public record MoneyLock(String tenantId, String lockId, String partyId, String accountId, Money amount, Status status,
                        String coreLienId, Instant lockedAt, Instant unlockRequestedAt, Instant unlockAt, String unlockAuthRef,
                        String unlockAuthMethod, Instant releasedAt) {

    public enum Status { PLACING, LOCKED, UNLOCKING, RELEASED }

    public MoneyLock {
        Objects.requireNonNull(tenantId, "tenantId");
        Objects.requireNonNull(lockId, "lockId");
        Objects.requireNonNull(partyId, "partyId");
        Objects.requireNonNull(accountId, "accountId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(lockedAt, "lockedAt");
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("a lock needs a positive amount");
        }
    }

    public static MoneyLock placing(String tenantId, String lockId, String partyId, String accountId, Money amount, Instant at) {
        return new MoneyLock(tenantId, lockId, partyId, accountId, amount, Status.PLACING, null, at, null, null, null, null, null);
    }

    public MoneyLock locked(String lienId) {
        return new MoneyLock(tenantId, lockId, partyId, accountId, amount, Status.LOCKED, Objects.requireNonNull(lienId, "lienId"),
                lockedAt, null, null, null, null, null);
    }

    /** @throws IllegalStateException unless {@code LOCKED} */
    public MoneyLock unlockRequested(Instant now, Duration wait, String authRef, String authMethod) {
        if (status != Status.LOCKED) {
            throw new IllegalStateException("only a LOCKED lock can be asked to unlock, was " + status);
        }
        if (authRef == null || authRef.isBlank() || authMethod == null || authMethod.isBlank()) {
            throw new IllegalArgumentException("an unlock needs the step-up proof");
        }
        return new MoneyLock(tenantId, lockId, partyId, accountId, amount, Status.UNLOCKING, coreLienId, lockedAt, now,
                now.plus(wait), authRef, authMethod, null);
    }

    /** Back to {@code LOCKED}, with no proof kept: a later unlock needs a new step-up. Only while the wait runs. */
    public MoneyLock unlockCancelled(Instant now) {
        if (!cancellable(now)) {
            throw new IllegalStateException("no unlock to cancel");
        }
        return locked(coreLienId);
    }

    public boolean cancellable(Instant now) {
        return status == Status.UNLOCKING && now.isBefore(unlockAt);
    }

    public boolean hasStepUpProof() {
        return unlockAuthRef != null && !unlockAuthRef.isBlank() && unlockAuthMethod != null && !unlockAuthMethod.isBlank();
    }

    /** True when the core may be asked to release: proof recorded and the wait elapsed. */
    /** The proof and the lien are recorded; whether the wait has elapsed is decided by the store, on the database clock. */
    public boolean releasableWhenDue() {
        return status == Status.UNLOCKING && hasStepUpProof() && coreLienId != null;
    }

    public boolean releasable(Instant now) {
        return releasableWhenDue() && !now.isBefore(unlockAt);
    }

    public MoneyLock released(Instant now) {
        return new MoneyLock(tenantId, lockId, partyId, accountId, amount, Status.RELEASED, coreLienId, lockedAt, unlockRequestedAt,
                unlockAt, unlockAuthRef, unlockAuthMethod, now);
    }

    public boolean active() {
        return status == Status.LOCKED || status == Status.UNLOCKING;
    }
}
