package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.MoneyLockUseCase;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.MoneyLockEvents;
import com.horus.bap.payments.application.port.out.MoneyLockStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.MoneyLock;
import com.horus.bap.payments.domain.model.MoneyLock.Status;
import com.horus.bap.payments.domain.model.MoneyLockAudit;
import com.horus.bap.payments.domain.model.MoneyLockAudit.Action;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Money Lock (D-102). Locking places a core lien at once. An unlock needs the customer's step-up, spent once at iam, and then a
 * wait; the customer can cancel during the wait without a step-up. The core releases a lien on the caller's word, so this service is
 * the control: it records who proved the restriction (the iam authorisation reference and method) before it asks the core to
 * release, it asks only for a lock that holds that record whose wait has elapsed, and it names the restriction it was placed with.
 *
 * <p>The core and iam are called outside any transaction. A state change, its audit row and its outbox event commit together.
 */
public class MoneyLockService implements MoneyLockUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(MoneyLockService.class);
    /** The restriction every Money Lock lien carries; it is part of the core-acl contract, not a business value. */
    static final String RESTRICTION = "STEP_UP";
    /** The contract limit of {@code accountId} (MoneyLockRequest). */
    static final int MAX_ACCOUNT_ID = 34;

    private final MoneyLockStore store;
    private final CoreLiens liens;
    private final CoreAccounts accounts;
    private final CustomerStepUp stepUp;
    private final MoneyLockEvents events;
    private final Transactions tx;
    private final Clock clock;
    private final MoneyLockPolicy policy;
    private final AlertService alerts;

    public MoneyLockService(MoneyLockStore store, CoreLiens liens, CoreAccounts accounts, CustomerStepUp stepUp,
                            MoneyLockEvents events, Transactions tx, Clock clock, MoneyLockPolicy policy, AlertService alerts) {
        this.alerts = alerts;
        this.store = store;
        this.liens = liens;
        this.accounts = accounts;
        this.stepUp = stepUp;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.policy = policy;
    }

    @Override
    public MoneyLock lock(String tenantId, String customerId, String key, String accountId, Money amount, String correlationId) {
        requireEnabled();
        if (amount == null || amount.isNegative() || amount.isZero()) {
            throw ProblemException.validation("amount", "must be more than zero");
        }
        if (accountId == null || accountId.isBlank() || accountId.length() > MAX_ACCOUNT_ID) {
            throw ProblemException.validation("accountId", "must be 1 to " + MAX_ACCOUNT_ID + " characters");
        }
        AccountFacts account = ownAccount(tenantId, customerId, accountId);
        if (!account.currency().equals(amount.currency().getCurrencyCode())) {
            throw ProblemException.validation("amount.currency", "must be " + account.currency());
        }
        String lockId = "lck_" + digest(tenantId, customerId, key).substring(0, 32);
        Instant now = clock.instant();
        MoneyLock row = tx.inTransaction(() -> {
            Optional<MoneyLock> same = store.find(tenantId, customerId, lockId);
            if (same.isPresent()) {
                return same.get();
            }
            if (store.openOnAccount(tenantId, account.accountId()).isPresent()
                    || !store.insert(MoneyLock.placing(tenantId, lockId, customerId, account.accountId(), amount, now))) {
                throw ProblemException.conflict("MONEY_LOCK_ALREADY_ON", "Money Lock is already on for this account.");
            }
            return store.find(tenantId, customerId, lockId).orElseThrow();
        });
        if (row.status() != Status.PLACING) {
            return row;
        }
        CoreLiens.PlaceOutcome outcome;
        try {
            outcome = liens.place(tenantId, lockId, row.accountId(), row.amount(), RESTRICTION, "lien-" + lockId);
        } catch (CoreAccounts.CoreUnavailable e) {
            // The row stays PLACING: a retry with the same key reaches the same lien at the core.
            LOG.warn("money lock {} not confirmed: core unavailable ({})", lockId, e.getMessage());
            throw coreUnavailable();
        }
        return switch (outcome) {
            case CoreLiens.Refused r -> {
                tx.inTransaction(() -> {
                    store.deletePlacing(tenantId, lockId);
                    store.audit(new MoneyLockAudit(tenantId, lockId, Action.LOCK_REFUSED, customerId, null, null, r.code(), clock.instant()));
                    return null;
                });
                throw refusal(r.code());
            }
            case CoreLiens.Placed p -> tx.inTransaction(() -> {
                MoneyLock locked = row.locked(p.lienId());
                if (store.update(locked, Status.PLACING)) {
                    store.audit(new MoneyLockAudit(tenantId, lockId, Action.LOCKED, customerId, null, null, row.amount().toString(),
                            clock.instant()));
                    events.locked(locked, correlationId);
                    return locked;
                }
                return store.find(tenantId, customerId, lockId).orElseThrow();
            });
        };
    }

    @Override
    public List<View> list(String tenantId, String customerId, String correlationId) {
        requireEnabled();
        List<View> views = new ArrayList<>();
        for (MoneyLock lock : store.active(tenantId, customerId)) {
            Optional<com.horus.bap.payments.domain.model.AccountBalance> balance;
            List<CoreLiens.Lien> coreLiens;
            try {
                balance = accounts.balance(tenantId, lock.accountId());
                coreLiens = liens.list(tenantId, lock.accountId());
            } catch (CoreAccounts.CoreUnavailable e) {
                throw coreUnavailable();
            }
            Optional<CoreLiens.Lien> ours = coreLiens.stream().filter(l -> l.lienId().equals(lock.coreLienId())).findFirst();
            if (ours.isPresent() && !ours.get().active()) {
                reconcile(lock, correlationId);
                continue;
            }
            if (balance.isEmpty()) {
                continue;
            }
            Money locked = Money.zero(lock.amount().currency().getCurrencyCode());
            for (CoreLiens.Lien l : coreLiens) {
                if (l.active()) {
                    locked = locked.plus(l.amount());
                }
            }
            Money total = balance.get().balance();
            views.add(new View(lock, total, total.minus(locked)));
        }
        return List.copyOf(views);
    }

    @Override
    public Availability availability(String tenantId, String customerId, String accountId) {
        requireEnabled();
        if (accountId == null || accountId.isBlank() || accountId.length() > MAX_ACCOUNT_ID) {
            throw ProblemException.validation("accountId", "must be 1 to " + MAX_ACCOUNT_ID + " characters");
        }
        AccountFacts account = ownAccount(tenantId, customerId, accountId.trim());
        try {
            com.horus.bap.payments.domain.model.AccountBalance balance = accounts.balance(tenantId, account.accountId())
                    .orElseThrow(() -> ProblemException.notFound("ACCOUNT_NOT_FOUND", "There is no account " + accountId + " for you."));
            Money locked = Money.zero(account.currency());
            for (CoreLiens.Lien l : liens.list(tenantId, account.accountId())) {
                if (l.active()) {
                    locked = locked.plus(l.amount());
                }
            }
            return new Availability(account.accountId(), balance.balance(), balance.balance().minus(locked));
        } catch (CoreAccounts.CoreUnavailable e) {
            throw coreUnavailable();
        }
    }

    @Override
    public MoneyLock read(String tenantId, String customerId, String lockId) {
        requireEnabled();
        return store.find(tenantId, customerId, lockId).filter(l -> l.status() != Status.PLACING)
                .orElseThrow(() -> ProblemException.notFound("MONEY_LOCK_NOT_FOUND", "There is no Money Lock like this for you."));
    }

    @Override
    public java.time.Duration unlockWait() {
        requireEnabled();
        return policy.unlockWait();
    }

    /** The core released or expired the lien on its own, for example by a branch release inside the bank's core (D-102). */
    private void reconcile(MoneyLock lock, String correlationId) {
        Instant now = clock.instant();
        tx.inTransaction(() -> {
            MoneyLock released = lock.released(now);
            if (store.update(released, lock.status())) {
                store.audit(new MoneyLockAudit(lock.tenantId(), lock.lockId(), Action.RELEASED_BY_CORE, MoneyLockAudit.CORE,
                        lock.unlockAuthRef(), lock.unlockAuthMethod(), "the core reports the lien is no longer active", now));
                events.released(released, "CORE", correlationId);
                alerts.moneyLockReleased(released, now, correlationId);
            }
            return null;
        });
    }

    @Override
    public MoneyLock requestUnlock(String tenantId, String customerId, String key, String lockId, String stepUpToken,
                                   String correlationId) {
        requireEnabled();
        MoneyLock lock = own(tenantId, customerId, lockId);
        if (lock.status() != Status.LOCKED) {
            throw stateConflict();
        }
        CustomerStepUp.Consumed proof = spend(tenantId, customerId, key, stepUpToken, lock);
        Instant now = clock.instant();
        return tx.inTransaction(() -> {
            if (!store.useStepUp(tenantId, proof.authorisationRef(), lockId, now)) {
                LOG.warn("money lock {} unlock refused: step-up {} was already used", lockId, proof.authorisationRef());
                throw stepUpInvalid();
            }
            MoneyLock unlocking = lock.unlockRequested(now, policy.unlockWait(), proof.authorisationRef(), proof.authMethod());
            if (!store.update(unlocking, Status.LOCKED)) {
                throw stateConflict();
            }
            store.audit(new MoneyLockAudit(tenantId, lockId, Action.UNLOCK_REQUESTED, customerId, proof.authorisationRef(),
                    proof.authMethod(), "unlockAt " + unlocking.unlockAt(), now));
            events.unlockRequested(unlocking, correlationId);
            alerts.unlockRequested(unlocking, correlationId);
            return unlocking;
        });
    }

    @Override
    public MoneyLock cancelUnlock(String tenantId, String customerId, String lockId, String correlationId) {
        requireEnabled();
        MoneyLock lock = own(tenantId, customerId, lockId);
        Instant now = clock.instant();
        if (!lock.cancellable(now)) {
            throw stateConflict();
        }
        return tx.inTransaction(() -> {
            MoneyLock kept = lock.unlockCancelled(now);
            // The wait is judged on the database clock, the same one the release job uses, so cancel and release cannot both win.
            if (!store.cancelUnlockBeforeDue(kept)) {
                throw stateConflict();
            }
            store.audit(new MoneyLockAudit(tenantId, lockId, Action.UNLOCK_CANCELLED, customerId, null, null, "no step-up needed", now));
            events.unlockCancelled(kept, correlationId);
            return kept;
        });
    }

    @Override
    public int releaseDue(int batch) {
        if (!policy.enabled()) {
            return 0;
        }
        int done = 0;
        for (MoneyLock claimed : tx.inTransaction(() -> store.claimDue(policy.releaseLease(), batch))) {
            try {
                if (release(claimed)) {
                    done++;
                }
            } catch (RuntimeException e) {
                // The claim lapses with its lease and the release is tried again; the core release is idempotent.
                LOG.warn("money lock {} not released yet: {}", claimed.lockId(), e.getMessage());
            }
        }
        return done;
    }

    private boolean release(MoneyLock claimed) {
        Instant now = clock.instant();
        // Under a row lock, confirm the lock is still due and unlocking, and audit the proof relied on before the core is asked. A cancel
        // that committed first leaves nothing to release; once the wait is due by the database clock no cancel can succeed.
        Optional<MoneyLock> due = tx.inTransaction(() -> {
            Optional<MoneyLock> current = store.lockDueForRelease(claimed.tenantId(), claimed.lockId());
            if (current.isEmpty()) {
                return Optional.<MoneyLock>empty();
            }
            MoneyLock l = current.get();
            if (!l.releasableWhenDue()) {
                // The core takes the caller's word, so a lock without a recorded proof is never released.
                store.audit(new MoneyLockAudit(l.tenantId(), l.lockId(), Action.RELEASE_REFUSED_NO_PROOF, MoneyLockAudit.SYSTEM,
                        null, null, "no recorded step-up proof; the core was not asked", now));
                return Optional.<MoneyLock>empty();
            }
            store.auditOnce(new MoneyLockAudit(l.tenantId(), l.lockId(), Action.RELEASE_AUTHORISED, MoneyLockAudit.SYSTEM,
                    l.unlockAuthRef(), l.unlockAuthMethod(), "wait elapsed at " + l.unlockAt() + "; restriction " + RESTRICTION, now));
            return current;
        });
        if (due.isEmpty()) {
            return false;
        }
        MoneyLock lock = due.get();
        boolean released = liens.release(lock.tenantId(), lock.coreLienId(), RESTRICTION);
        String by = released ? "WAIT_ELAPSED" : "CORE";
        Instant at = clock.instant();
        return tx.inTransaction(() -> {
            MoneyLock freed = lock.released(at);
            if (!store.update(freed, Status.UNLOCKING)) {
                return false;
            }
            store.audit(new MoneyLockAudit(lock.tenantId(), lock.lockId(), released ? Action.RELEASED : Action.RELEASED_BY_CORE,
                    MoneyLockAudit.SYSTEM, lock.unlockAuthRef(), lock.unlockAuthMethod(),
                    released ? "core released the lien" : "the lien had already lapsed at the core", at));
            events.released(freed, by, null);
            alerts.moneyLockReleased(freed, at, null);
            return true;
        });
    }

    @Override
    public int reconcilePlacing(int batch) {
        if (!policy.enabled()) {
            return 0;
        }
        int done = 0;
        for (MoneyLock stuck : tx.inTransaction(() -> store.claimStalePlacing(policy.placingStaleAfter(), policy.releaseLease(), batch))) {
            try {
                if (settlePlacing(stuck)) {
                    done++;
                }
            } catch (CoreAccounts.CoreUnavailable e) {
                LOG.warn("money lock {} still PLACING: core unavailable ({})", stuck.lockId(), e.getMessage());
            } catch (RuntimeException e) {
                LOG.warn("money lock {} could not be settled yet: {}", stuck.lockId(), e.getMessage());
            }
        }
        return done;
    }

    /** Asks the core, in the lock's own tenant, whether it holds the lien for this lock, and either adopts it or drops the row. */
    private boolean settlePlacing(MoneyLock stuck) {
        Optional<CoreLiens.Lien> lien = liens.list(stuck.tenantId(), stuck.accountId()).stream()
                .filter(l -> stuck.lockId().equals(l.reference())).findFirst();
        Instant now = clock.instant();
        if (lien.isPresent() && lien.get().active()) {
            return tx.inTransaction(() -> {
                MoneyLock locked = stuck.locked(lien.get().lienId());
                if (!store.update(locked, Status.PLACING)) {
                    return false;
                }
                store.audit(new MoneyLockAudit(stuck.tenantId(), stuck.lockId(), Action.PLACING_ADOPTED, MoneyLockAudit.SYSTEM, null,
                        null, "the core holds lien " + lien.get().lienId(), now));
                events.locked(locked, null);
                return true;
            });
        }
        // No live lien at the core: nothing is held, so the stuck row is dropped and the account is free again.
        return tx.inTransaction(() -> {
            store.deletePlacing(stuck.tenantId(), stuck.lockId());
            store.audit(new MoneyLockAudit(stuck.tenantId(), stuck.lockId(), Action.PLACING_ABANDONED, MoneyLockAudit.SYSTEM, null,
                    null, lien.isPresent() ? "the core's lien is " + lien.get().status() : "the core holds no lien for this lock", now));
            return true;
        });
    }

    private MoneyLock own(String tenantId, String customerId, String lockId) {
        return store.find(tenantId, customerId, lockId).filter(MoneyLock::active)
                .orElseThrow(() -> ProblemException.notFound("MONEY_LOCK_NOT_FOUND", "There is no Money Lock like this for you."));
    }

    private AccountFacts ownAccount(String tenantId, String customerId, String accountId) {
        AccountFacts facts;
        try {
            facts = accounts.facts(tenantId, accountId).orElse(null);
        } catch (CoreAccounts.CoreUnavailable e) {
            throw coreUnavailable();
        }
        if (facts == null || !customerId.equals(facts.partyId())) {
            throw ProblemException.notFound("ACCOUNT_NOT_FOUND", "There is no account " + accountId + " for you.");
        }
        if (!"ACTIVE".equals(facts.status())) {
            throw ProblemException.unprocessable("ACCOUNT_NOT_ACTIVE", "Account not open", "Money can only be locked on an active account.");
        }
        return facts;
    }

    private CustomerStepUp.Consumed spend(String tenantId, String customerId, String key, String token, MoneyLock lock) {
        Map<String, String> binding = new LinkedHashMap<>();
        binding.put("lockId", lock.lockId());
        binding.put("accountId", lock.accountId());
        binding.put("currency", lock.amount().currency().getCurrencyCode());
        binding.put("amountMinor", Long.toString(lock.amount().minorUnits()));
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(tenantId, customerId, "pay-lock-" + digest(tenantId, customerId, lock.lockId(), key), token,
                    policy.unlockAction(), binding);
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("money lock {} not unlocked: iam step-up unavailable ({})", lock.lockId(), e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing changed. Repeat the call with the same key.");
        }
        return switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused r -> {
                LOG.info("money lock {} not unlocked: iam refused the step-up ({})", lock.lockId(), r.code());
                throw stepUpInvalid();
            }
        };
    }

    private void requireEnabled() {
        if (!policy.enabled()) {
            throw ProblemException.notFound("FEATURE_NOT_ENABLED", "Money Lock is not available.");
        }
    }

    private static ProblemException refusal(String code) {
        if ("INSUFFICIENT_FUNDS".equals(code)) {
            return ProblemException.unprocessable("MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE", "Amount too high",
                    "The amount is more than the available balance, so nothing was locked.");
        }
        return ProblemException.unprocessable("MONEY_LOCK_REFUSED", "Lock refused", "The bank could not lock this amount.");
    }

    private static ProblemException stateConflict() {
        return ProblemException.conflict("MONEY_LOCK_STATE_CONFLICT", "This Money Lock cannot be changed this way now.");
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The customer's step-up does not approve this unlock. Ask the customer to confirm again.");
    }

    private static ProblemException coreUnavailable() {
        return ProblemException.unavailable("CORE_UNAVAILABLE", "Your account could not be reached just now. Try again in a moment.");
    }

    private static String digest(String... parts) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(String.join("\n", parts).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
