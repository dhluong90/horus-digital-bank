package com.horus.bap.payments.application.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.MoneyLockUseCase.View;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.MoneyLockEvents;
import com.horus.bap.payments.application.port.out.MoneyLockStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.AccountBalance;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.horus.bap.payments.domain.model.AccountHolder;
import com.horus.bap.payments.domain.model.MoneyLock;
import com.horus.bap.payments.domain.model.MoneyLock.Status;
import com.horus.bap.payments.domain.model.MoneyLockAudit;
import com.horus.bap.payments.domain.model.MoneyLockAudit.Action;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Money Lock rules with the ports faked. Satish (C-1001) holds SGD 6,000.00 in savings 100-200001-1 and locks SGD 5,000.00 (D-102:
 * the unlock needs a step-up and a 48 hour wait; cancelling it needs none). The fake core follows the core-acl contract 1.2.0:
 * available = balance less active liens and holds, and a lien is released only when the caller names its restriction.
 */
class MoneyLockServiceTest {

    static final String ACC = "100-200001-1";
    static final Instant T0 = Instant.parse("2026-12-12T09:00:00Z");

    /** Core with balances, liens and holds, in one place, per tenant. */
    static final class FakeCore implements CoreLiens, CoreAccounts {
        final Map<String, Long> balance = new LinkedHashMap<>();
        final Map<String, Lien> liens = new LinkedHashMap<>();
        final Map<String, String> restriction = new LinkedHashMap<>();
        final Map<String, String> lienOwner = new LinkedHashMap<>();
        final List<String> releaseCalls = new ArrayList<>();
        final Map<String, String> placedKeys = new LinkedHashMap<>();
        int placeCalls;
        boolean down;
        boolean failRelease;
        boolean listDown;
        boolean loseAnswer;

        long available(String tenant, String account) {
            long locked = liens.values().stream().filter(l -> l.active() && lienOwner.get(l.lienId()).equals(tenant + "/" + account))
                    .mapToLong(l -> l.amount().minorUnits()).sum();
            return balance.get(tenant + "/" + account) - locked;
        }

        @Override
        public PlaceOutcome place(String tenantId, String lockId, String accountId, Money amount, String releaseRestriction, String key) {
            placeCalls++;
            if (down) {
                throw new CoreUnavailable("down", null);
            }
            if (placedKeys.containsKey(key)) {
                return new Placed(placedKeys.get(key));
            }
            if (amount.minorUnits() > available(tenantId, accountId)) {
                return new Refused("INSUFFICIENT_FUNDS");
            }
            String id = "LIN-" + (liens.size() + 1);
            liens.put(id, new Lien(id, lockId, amount, "ACTIVE"));
            restriction.put(id, releaseRestriction);
            lienOwner.put(id, tenantId + "/" + accountId);
            placedKeys.put(key, id);
            if (loseAnswer) {
                throw new CoreUnavailable("timeout", null);
            }
            return new Placed(id);
        }

        @Override
        public boolean release(String tenantId, String lienId, String satisfiedRestriction) {
            releaseCalls.add(lienId + ":" + satisfiedRestriction);
            if (failRelease) {
                throw new CoreUnavailable("down", null);
            }
            if (!restriction.get(lienId).equals(satisfiedRestriction)) {
                throw new CoreUnavailable("CORE_LIEN_RESTRICTION_NOT_MET", null);
            }
            Lien l = liens.get(lienId);
            liens.put(lienId, new Lien(lienId, l.reference(), l.amount(), "RELEASED"));
            return true;
        }

        @Override
        public List<Lien> list(String tenantId, String accountId) {
            if (listDown) {
                throw new CoreUnavailable("down", null);
            }
            return liens.values().stream().filter(l -> lienOwner.get(l.lienId()).equals(tenantId + "/" + accountId)).toList();
        }

        @Override
        public Optional<AccountFacts> facts(String tenantId, String accountId) {
            return tenantId.equals("bank-a") && accountId.equals(ACC)
                    ? Optional.of(new AccountFacts(ACC, "C-1001", "SAVINGS", "SGD", "ACTIVE", List.of())) : Optional.empty();
        }

        @Override
        public Optional<AccountBalance> balance(String tenantId, String accountId) {
            Long b = balance.get(tenantId + "/" + accountId);
            return b == null ? Optional.empty() : Optional.of(new AccountBalance(accountId, "C-1001", "SAVINGS", "SGD",
                    Money.ofMinor("SGD", b), Money.ofMinor("SGD", available(tenantId, accountId)), T0));
        }

        @Override
        public Optional<AccountHolder> holder(String tenantId, String accountId) {
            return Optional.empty();
        }
    }

    /** Pattern B channel holds at the same core: refused when more than what is available, as the core does. */
    record FakeHolds(FakeCore core) implements CoreHolds {
        @Override
        public PlaceOutcome place(String tenantId, String paymentId, String accountId, Money amount, Instant expiresAt) {
            return amount.minorUnits() > core.available(tenantId, accountId)
                    ? new Insufficient("INSUFFICIENT_FUNDS", "The available balance does not cover the amount.")
                    : new Placed("HLD-" + paymentId);
        }

        @Override
        public void release(String tenantId, String holdId, String paymentId) {
        }
    }

    static final class MemoryStore implements MoneyLockStore {
        final Map<String, MoneyLock> rows = new LinkedHashMap<>();
        final List<MoneyLockAudit> audit = new ArrayList<>();
        final List<String> usedRefs = new ArrayList<>();
        /** The database clock; replicas share it, while each replica's own clock may differ. */
        Supplier<Instant> db = () -> T0;
        /** Runs between the claim and the re-check, where another replica may act. */
        Runnable afterClaim = () -> { };

        @Override
        public boolean insert(MoneyLock l) {
            if (rows.containsKey(l.tenantId() + "/" + l.lockId()) || openOnAccount(l.tenantId(), l.accountId()).isPresent()) {
                return false;
            }
            rows.put(l.tenantId() + "/" + l.lockId(), l);
            return true;
        }

        @Override
        public Optional<MoneyLock> find(String tenantId, String partyId, String lockId) {
            return Optional.ofNullable(rows.get(tenantId + "/" + lockId)).filter(l -> l.partyId().equals(partyId));
        }

        @Override
        public Optional<MoneyLock> openOnAccount(String tenantId, String accountId) {
            return rows.values().stream().filter(l -> l.tenantId().equals(tenantId) && l.accountId().equals(accountId)
                    && l.status() != Status.RELEASED).findFirst();
        }

        @Override
        public List<MoneyLock> active(String tenantId, String partyId) {
            return rows.values().stream().filter(l -> l.tenantId().equals(tenantId) && l.partyId().equals(partyId) && l.active()).toList();
        }

        @Override
        public boolean update(MoneyLock l, Status expected) {
            MoneyLock cur = rows.get(l.tenantId() + "/" + l.lockId());
            if (cur == null || cur.status() != expected) {
                return false;
            }
            rows.put(l.tenantId() + "/" + l.lockId(), l);
            return true;
        }

        @Override
        public void deletePlacing(String tenantId, String lockId) {
            rows.remove(tenantId + "/" + lockId);
        }

        @Override
        public boolean useStepUp(String tenantId, String ref, String lockId, Instant at) {
            return !usedRefs.contains(tenantId + "/" + ref) && usedRefs.add(tenantId + "/" + ref);
        }

        @Override
        public void audit(MoneyLockAudit row) {
            audit.add(row);
        }

        @Override
        public boolean auditOnce(MoneyLockAudit row) {
            if (audit.stream().anyMatch(a -> a.lockId().equals(row.lockId()) && a.action() == row.action())) {
                return false;
            }
            audit.add(row);
            return true;
        }

        @Override
        public boolean cancelUnlockBeforeDue(MoneyLock kept) {
            MoneyLock cur = rows.get(kept.tenantId() + "/" + kept.lockId());
            if (cur == null || cur.status() != Status.UNLOCKING || !db.get().isBefore(cur.unlockAt())) {
                return false;
            }
            rows.put(kept.tenantId() + "/" + kept.lockId(), kept);
            return true;
        }

        @Override
        public List<MoneyLock> claimDue(Duration lease, int limit) {
            List<MoneyLock> due = rows.values().stream().filter(l -> l.status() == Status.UNLOCKING && !l.unlockAt().isAfter(db.get()))
                    .limit(limit).toList();
            afterClaim.run();
            return due;
        }

        @Override
        public Optional<MoneyLock> lockDueForRelease(String tenantId, String lockId) {
            return Optional.ofNullable(rows.get(tenantId + "/" + lockId))
                    .filter(l -> l.status() == Status.UNLOCKING && !l.unlockAt().isAfter(db.get()));
        }

        @Override
        public List<MoneyLock> claimStalePlacing(Duration age, Duration lease, int limit) {
            return rows.values().stream().filter(l -> l.status() == Status.PLACING && l.lockedAt().isBefore(db.get().minus(age)))
                    .limit(limit).toList();
        }

        List<Action> actions(String lockId) {
            return audit.stream().filter(a -> a.lockId().equals(lockId)).map(MoneyLockAudit::action).toList();
        }
    }

    static final class Events implements MoneyLockEvents {
        final List<String> log = new ArrayList<>();

        @Override
        public void locked(MoneyLock l, String c) {
            log.add("locked:" + l.lockId());
        }

        @Override
        public void unlockRequested(MoneyLock l, String c) {
            log.add("unlock-requested:" + l.lockId());
        }

        @Override
        public void unlockCancelled(MoneyLock l, String c) {
            log.add("unlock-cancelled:" + l.lockId());
        }

        @Override
        public void released(MoneyLock l, String by, String c) {
            log.add("released:" + by + ":" + l.lockId());
        }
    }

    static final class MutableClock extends Clock {
        Instant now = T0;

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final FakeCore core = new FakeCore();
    final MemoryStore store = new MemoryStore();
    final Events events = new Events();
    final MutableClock clock = new MutableClock();
    final List<String> stepUpCalls = new ArrayList<>();
    CustomerStepUp.Outcome stepUpAnswer = new CustomerStepUp.Consumed("sup_01", "PASSKEY", T0);
    boolean iamDown;
    MoneyLockService service;

    final Transactions tx = new Transactions() {
        @Override
        public <T> T inTransaction(Supplier<T> work) {
            return work.get();
        }
    };

    MoneyLockService newService(boolean enabled) {
        CustomerStepUp iam = (tenant, customer, key, token, action, binding) -> {
            if (iamDown) {
                throw new CustomerStepUp.Unavailable("down", null);
            }
            stepUpCalls.add(tenant + "/" + customer + "/" + action + "/" + binding);
            return stepUpAnswer;
        };
        return new MoneyLockService(store, core, core, iam, events, tx, clock,
                new MoneyLockPolicy(enabled, Duration.ofHours(48), "MONEY_LOCK_UNLOCK", Duration.ofMinutes(2), Duration.ofMinutes(5)), org.mockito.Mockito.mock(AlertService.class));
    }

    @BeforeEach
    void setUp() {
        store.db = clock::instant;
        core.balance.put("bank-a/" + ACC, 600_000L);
        service = newService(true);
    }

    static Money sgd(long minor) {
        return Money.ofMinor("SGD", minor);
    }

    MoneyLock lock5000() {
        return service.lock("bank-a", "C-1001", "key-1", ACC, sgd(500_000), "corr");
    }

    @Test
    void lockUnlockWaitAndReleaseHappyPath() {
        MoneyLock locked = lock5000();
        assertThat(locked.status()).isEqualTo(Status.LOCKED);
        assertThat(locked.coreLienId()).isEqualTo("LIN-1");

        List<View> views = service.list("bank-a", "C-1001", "corr");
        assertThat(views).hasSize(1);
        assertThat(views.get(0).balance()).isEqualTo(sgd(600_000));
        assertThat(views.get(0).available()).isEqualTo(sgd(100_000));

        MoneyLock unlocking = service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        assertThat(unlocking.status()).isEqualTo(Status.UNLOCKING);
        assertThat(unlocking.unlockAt()).isEqualTo(T0.plus(Duration.ofHours(48)));
        assertThat(stepUpCalls).hasSize(1).first().asString().contains("MONEY_LOCK_UNLOCK").contains("amountMinor=500000");

        assertThat(service.releaseDue(10)).isZero();
        assertThat(core.releaseCalls).isEmpty();

        clock.now = T0.plus(Duration.ofHours(48));
        assertThat(service.releaseDue(10)).isEqualTo(1);
        assertThat(core.releaseCalls).containsExactly("LIN-1:STEP_UP");
        assertThat(store.rows.get("bank-a/" + locked.lockId()).status()).isEqualTo(Status.RELEASED);
        assertThat(core.available("bank-a", ACC)).isEqualTo(600_000);
        assertThat(service.list("bank-a", "C-1001", "corr")).isEmpty();

        // Every state change has an audit row and an event; the proof is audited before the core is asked.
        assertThat(store.actions(locked.lockId())).containsExactly(Action.LOCKED, Action.UNLOCK_REQUESTED, Action.RELEASE_AUTHORISED,
                Action.RELEASED);
        MoneyLockAudit authorised = store.audit.get(2);
        assertThat(authorised.authorisationRef()).isEqualTo("sup_01");
        assertThat(authorised.authMethod()).isEqualTo("PASSKEY");
        assertThat(events.log).containsExactly("locked:" + locked.lockId(), "unlock-requested:" + locked.lockId(),
                "released:WAIT_ELAPSED:" + locked.lockId());
    }

    @Test
    void replayWithTheSameKeyLocksOnce() {
        MoneyLock first = lock5000();
        MoneyLock again = lock5000();
        assertThat(again.lockId()).isEqualTo(first.lockId());
        assertThat(core.liens).hasSize(1);
        assertThat(events.log).hasSize(1);
    }

    @Test
    void retryAfterACoreTimeoutFindsTheSameLien() {
        core.down = true;
        assertThatThrownBy(this::lock5000).isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("CORE_UNAVAILABLE"));
        core.down = false;
        MoneyLock locked = lock5000();
        assertThat(locked.status()).isEqualTo(Status.LOCKED);
        assertThat(core.liens).hasSize(1);
    }

    @Test
    void anAmountAboveTheAvailableBalanceLocksNothing() {
        assertThatThrownBy(() -> service.lock("bank-a", "C-1001", "key-1", ACC, sgd(700_000), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.status()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE");
                });
        assertThat(store.rows).isEmpty();
        assertThat(store.actions(store.audit.get(0).lockId())).containsExactly(Action.LOCK_REFUSED);
    }

    @Test
    void aSecondLockOnTheSameAccountIsRefused() {
        lock5000();
        assertThatThrownBy(() -> service.lock("bank-a", "C-1001", "key-9", ACC, sgd(100_000), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("MONEY_LOCK_ALREADY_ON"));
    }

    @Test
    void anotherCustomersAccountIsNotFound() {
        assertThatThrownBy(() -> service.lock("bank-a", "C-1002", "key-1", ACC, sgd(100), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void unlockWithoutAProvedStepUpIsRefusedAndTheLockStays() {
        MoneyLock locked = lock5000();
        stepUpAnswer = new CustomerStepUp.Refused("STEP_UP_TOKEN_INVALID");
        assertThatThrownBy(() -> service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_bad", "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("STEP_UP_INVALID"));
        iamDown = true;
        assertThatThrownBy(() -> service.requestUnlock("bank-a", "C-1001", "key-3", locked.lockId(), "sut_x", "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("STEP_UP_UNAVAILABLE"));
        assertThat(store.rows.get("bank-a/" + locked.lockId()).status()).isEqualTo(Status.LOCKED);
        clock.now = T0.plus(Duration.ofDays(30));
        assertThat(service.releaseDue(10)).isZero();
        assertThat(core.releaseCalls).isEmpty();
    }

    @Test
    void aStepUpReferenceCannotApproveTwoUnlocks() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        service.cancelUnlock("bank-a", "C-1001", locked.lockId(), "corr");
        assertThatThrownBy(() -> service.requestUnlock("bank-a", "C-1001", "key-3", locked.lockId(), "sut_y", "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("STEP_UP_INVALID"));
    }

    @Test
    void theReleaseJobNeverAsksTheCoreForALockWithoutARecordedProof() {
        MoneyLock locked = lock5000();
        // A row that reached UNLOCKING by some other route, with no proof: the core takes the caller's word, so we must not give it.
        MoneyLock forged = new MoneyLock("bank-a", locked.lockId(), "C-1001", ACC, sgd(500_000), Status.UNLOCKING, locked.coreLienId(), T0,
                T0, T0.plusSeconds(1), null, null, null);
        store.rows.put("bank-a/" + locked.lockId(), forged);
        clock.now = T0.plus(Duration.ofHours(1));
        assertThat(service.releaseDue(10)).isZero();
        assertThat(core.releaseCalls).isEmpty();
        assertThat(store.actions(locked.lockId())).contains(Action.RELEASE_REFUSED_NO_PROOF);
        assertThat(core.available("bank-a", ACC)).isEqualTo(100_000);
    }

    @Test
    void cancellingAnUnlockNeedsNoStepUpAndKeepsTheLock() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        assertThat(stepUpCalls).hasSize(1);

        clock.now = T0.plus(Duration.ofHours(10));
        MoneyLock kept = service.cancelUnlock("bank-a", "C-1001", locked.lockId(), "corr");
        assertThat(kept.status()).isEqualTo(Status.LOCKED);
        assertThat(kept.unlockAt()).isNull();
        assertThat(stepUpCalls).hasSize(1); // the cancel spent no step-up

        clock.now = T0.plus(Duration.ofHours(72));
        assertThat(service.releaseDue(10)).isZero();
        assertThat(core.releaseCalls).isEmpty();
        assertThat(core.available("bank-a", ACC)).isEqualTo(100_000);
        assertThat(store.actions(locked.lockId())).containsExactly(Action.LOCKED, Action.UNLOCK_REQUESTED, Action.UNLOCK_CANCELLED);
        assertThat(events.log).contains("unlock-cancelled:" + locked.lockId());
    }

    @Test
    void anUnlockCannotBeCancelledOnceTheWaitHasElapsed() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        clock.now = T0.plus(Duration.ofHours(48));
        assertThatThrownBy(() -> service.cancelUnlock("bank-a", "C-1001", locked.lockId(), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("MONEY_LOCK_STATE_CONFLICT"));
    }

    @Test
    void aCancelThatLandsBetweenTheClaimAndTheCoreCallMeansNoRelease() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        // Replica B's clock lags by two seconds: it still sees the wait running, while the database says it is due.
        clock.now = T0.plus(Duration.ofHours(48)).minusSeconds(2);
        store.db = () -> T0.plus(Duration.ofHours(48));
        // Another replica cancels after this one claimed the row. The cancel committed first, so the re-check finds nothing to release.
        store.afterClaim = () -> {
            store.afterClaim = () -> { };
            store.db = () -> T0.plus(Duration.ofHours(48)).minusSeconds(3);
            service.cancelUnlock("bank-a", "C-1001", locked.lockId(), "corr");
            store.db = () -> T0.plus(Duration.ofHours(48));
        };
        assertThat(service.releaseDue(10)).isZero();
        assertThat(core.releaseCalls).isEmpty();
        assertThat(store.rows.get("bank-a/" + locked.lockId()).status()).isEqualTo(Status.LOCKED);
        assertThat(store.actions(locked.lockId())).containsExactly(Action.LOCKED, Action.UNLOCK_REQUESTED, Action.UNLOCK_CANCELLED);
        assertThat(core.available("bank-a", ACC)).isEqualTo(100_000);
    }

    @Test
    void aCancelAtTheBoundaryIsRefusedOnTheDatabaseClockEvenWhenThisReplicaLags() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        clock.now = T0.plus(Duration.ofHours(48)).minusSeconds(1); // this replica thinks the wait still runs
        store.db = () -> T0.plus(Duration.ofHours(48));            // the database says it elapsed
        assertThatThrownBy(() -> service.cancelUnlock("bank-a", "C-1001", locked.lockId(), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("MONEY_LOCK_STATE_CONFLICT"));
        assertThat(service.releaseDue(10)).isEqualTo(1);
        assertThat(core.releaseCalls).containsExactly("LIN-1:STEP_UP");
    }

    @Test
    void aRetryAfterAFailedCoreReleaseAuditsTheAuthorisationOnce() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        clock.now = T0.plus(Duration.ofHours(48));
        core.failRelease = true;
        assertThat(service.releaseDue(10)).isZero();
        assertThat(service.releaseDue(10)).isZero();
        core.failRelease = false;
        assertThat(service.releaseDue(10)).isEqualTo(1);
        assertThat(store.actions(locked.lockId()).stream().filter(a -> a == Action.RELEASE_AUTHORISED)).hasSize(1);
    }

    @Test
    void aLockStuckPlacingIsAdoptedWhenTheCoreHoldsItsLien() {
        MoneyLock stuck = placeThenLoseTheAnswer();
        clock.now = T0.plus(Duration.ofMinutes(6));
        assertThat(service.reconcilePlacing(10)).isEqualTo(1);
        assertThat(store.rows.get("bank-a/" + stuck.lockId()).status()).isEqualTo(Status.LOCKED);
        assertThat(store.rows.get("bank-a/" + stuck.lockId()).coreLienId()).isEqualTo("LIN-1");
        assertThat(store.actions(stuck.lockId())).containsExactly(Action.PLACING_ADOPTED);
        assertThat(service.list("bank-a", "C-1001", "corr")).hasSize(1);
    }

    @Test
    void aLockStuckPlacingIsDroppedWhenTheCoreHoldsNoLienAndNothingIsHidden() {
        core.down = true;
        assertThatThrownBy(this::lock5000).isInstanceOf(ProblemException.class);
        core.down = false;
        clock.now = T0.plus(Duration.ofMinutes(6));
        assertThat(service.reconcilePlacing(10)).isEqualTo(1);
        assertThat(store.rows).isEmpty();
        assertThat(core.available("bank-a", ACC)).isEqualTo(600_000);
        assertThat(store.audit).extracting(MoneyLockAudit::action).containsExactly(Action.PLACING_ABANDONED);
        assertThat(lock5000().status()).isEqualTo(Status.LOCKED); // the account is free again
    }

    @Test
    void aRecentPlacingRowIsLeftAloneAndAnUnreachableCoreKeepsTheRow() {
        core.down = true;
        assertThatThrownBy(this::lock5000).isInstanceOf(ProblemException.class);
        clock.now = T0.plus(Duration.ofMinutes(4));
        assertThat(service.reconcilePlacing(10)).isZero();
        clock.now = T0.plus(Duration.ofMinutes(6));
        core.listDown = true;
        assertThat(service.reconcilePlacing(10)).isZero();
        assertThat(store.rows).hasSize(1);
    }

    @Test
    void anAccountIdLongerThanTheContractLimitIsRefusedBeforeAnyCoreCall() {
        assertThatThrownBy(() -> service.lock("bank-a", "C-1001", "key-9", "x".repeat(35), sgd(1_000), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("VALIDATION_FAILED"));
        assertThat(core.placeCalls).isZero();
    }

    /** The core placed the lien but the answer was lost: the row stays PLACING and the lien is live at the core. */
    private MoneyLock placeThenLoseTheAnswer() {
        core.loseAnswer = true;
        assertThatThrownBy(this::lock5000).isInstanceOf(ProblemException.class);
        core.loseAnswer = false;
        return store.rows.values().iterator().next();
    }

    @Test
    void theWaitIsTheConfiguredOneAndNothingIsFreedBeforeItElapses() {
        MoneyLock locked = lock5000();
        service.requestUnlock("bank-a", "C-1001", "key-2", locked.lockId(), "sut_x", "corr");
        clock.now = T0.plus(Duration.ofHours(48)).minusSeconds(1);
        assertThat(service.releaseDue(10)).isZero();
        assertThat(core.available("bank-a", ACC)).isEqualTo(100_000);
        clock.now = T0.plus(Duration.ofHours(48));
        assertThat(service.releaseDue(10)).isEqualTo(1);
        assertThat(core.available("bank-a", ACC)).isEqualTo(600_000);
    }

    @Test
    void aSecondTenantSeesNothing() {
        MoneyLock locked = lock5000();
        core.balance.put("bank-b/" + ACC, 600_000L);
        assertThat(service.list("bank-b", "C-1001", "corr")).isEmpty();
        assertThatThrownBy(() -> service.requestUnlock("bank-b", "C-1001", "key-2", locked.lockId(), "sut_x", "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("MONEY_LOCK_NOT_FOUND"));
        assertThatThrownBy(() -> service.cancelUnlock("bank-b", "C-1001", locked.lockId(), "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("MONEY_LOCK_NOT_FOUND"));
        // Another customer of the same tenant is refused the same way.
        assertThatThrownBy(() -> service.requestUnlock("bank-a", "C-1002", "key-2", locked.lockId(), "sut_x", "corr"))
                .isInstanceOfSatisfying(ProblemException.class, e -> assertThat(e.code()).isEqualTo("MONEY_LOCK_NOT_FOUND"));
        assertThat(stepUpCalls).isEmpty();
    }

    @Test
    void aPaymentAboveTheAvailableBalanceIsRefusedWhileFundsAreLocked() {
        lock5000();
        Instant expires = T0.plusSeconds(60);
        FakeHolds holds = new FakeHolds(core);
        // S$1,500.00 of a S$6,000.00 balance with S$5,000.00 locked: the same core refuses a channel hold above S$1,000.00.
        assertThat(holds.place("bank-a", "pay-1", ACC, sgd(150_000), expires)).isInstanceOf(CoreHolds.Insufficient.class);
        assertThat(holds.place("bank-a", "pay-2", ACC, sgd(100_000), expires)).isInstanceOf(CoreHolds.Placed.class);
    }

    @Test
    void aLienReleasedInsideTheCoreIsReconciledAndTheCustomerSeesItGone() {
        MoneyLock locked = lock5000();
        core.release("bank-a", locked.coreLienId(), "STEP_UP"); // a branch release inside the bank's core
        assertThat(service.list("bank-a", "C-1001", "corr")).isEmpty();
        assertThat(store.rows.get("bank-a/" + locked.lockId()).status()).isEqualTo(Status.RELEASED);
        assertThat(store.actions(locked.lockId())).contains(Action.RELEASED_BY_CORE);
        assertThat(events.log).contains("released:CORE:" + locked.lockId());
    }

    @Test
    void withTheFeatureOffEveryOperationAnswersNotFound() {
        MoneyLockService off = newService(false);
        assertThatThrownBy(() -> off.lock("bank-a", "C-1001", "k", ACC, sgd(100), "c"))
                .isInstanceOfSatisfying(ProblemException.class, e -> {
                    assertThat(e.status()).isEqualTo(404);
                    assertThat(e.code()).isEqualTo("FEATURE_NOT_ENABLED");
                });
        assertThat(off.releaseDue(10)).isZero();
    }
}
