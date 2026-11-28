package com.horus.bap.ledger.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.application.port.in.AccountQuery;
import com.horus.bap.ledger.application.port.in.HoldUseCase;
import com.horus.bap.ledger.application.port.in.TenantPolicyUseCase;
import com.horus.bap.ledger.application.port.out.CorePort;
import com.horus.bap.ledger.application.port.out.EventPublisher;
import com.horus.bap.ledger.application.port.out.LedgerStore;
import com.horus.bap.ledger.domain.model.Account;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.HoldState;
import com.horus.bap.ledger.domain.model.Journal;
import com.horus.bap.ledger.domain.model.TenantPolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Hold, capture, release and the account reads. The core answers first, then the ledger records the result; every
 * core call carries the caller's idempotency key, so a retry after a crash moves no money twice. Idempotent replay of
 * the whole request is done in front of this class.
 */
public class LedgerService implements HoldUseCase, AccountQuery, TenantPolicyUseCase {

    private final LedgerStore store;
    private final CorePort core;
    private final EventPublisher events;
    private final Supplier<String> holdIds;
    private final Supplier<String> journalIds;
    private final Clock clock;

    public LedgerService(LedgerStore store, CorePort core, EventPublisher events, Supplier<String> holdIds,
                         Supplier<String> journalIds, Clock clock) {
        this.store = store;
        this.core = core;
        this.events = events;
        this.holdIds = holdIds;
        this.journalIds = journalIds;
        this.clock = clock;
    }

    @Override
    public Hold place(PlaceHold c) {
        Account account = store.account(c.tenantId(), c.accountId())
                .orElseThrow(() -> new NotFound("ACCOUNT_NOT_FOUND", "Account " + c.accountId() + " not found"));
        Instant now = clock.instant();
        TenantPolicy policy = policyOf(c.tenantId());
        if (policy.isClosedAt(now) && policy.rejectsWhenClosed()) {
            throw new CoreClosed("The bank core is in close-of-business for tenant " + c.tenantId());
        }
        CorePort.CoreHold coreHold = viaCore(() -> core.placeHold(c.key(), account.coreAccountId(), c.amount(), c.paymentId()));
        Instant expiresAt = c.expiresAt() != null ? c.expiresAt() : now.plusSeconds(86_400);
        Hold hold = new Hold(c.tenantId(), holdIds.get(), c.paymentId(), c.accountId(), c.amount(), HoldState.PLACED,
                coreHold.coreHoldId(), now, c.key(), expiresAt);
        store.insertHold(hold);
        events.publish(c.tenantId(), "ledger.hold.placed.v1", hold.holdId(), c.correlationId(), holdEvent(hold));
        return hold;
    }

    @Override
    public Journal capture(CaptureHold c) {
        Hold hold = store.hold(c.tenantId(), c.holdId())
                .orElseThrow(() -> new NotFound("HOLD_NOT_FOUND", "Hold " + c.holdId() + " not found"));
        Journal existing = store.journalOfHold(c.tenantId(), hold.holdId()).orElse(null);
        if (hold.status() == HoldState.CAPTURED && existing != null && existing.isPosted()) {
            return existing;
        }
        if (!hold.canTransition()) {
            throw new HoldConflict("Hold " + hold.holdId() + " is " + hold.status());
        }
        Account debit = store.account(c.tenantId(), hold.accountId())
                .orElseThrow(() -> new NotFound("ACCOUNT_NOT_FOUND", "Account " + hold.accountId() + " not found"));
        Account credit = store.account(c.tenantId(), c.creditAccountId())
                .orElseThrow(() -> new NotFound("ACCOUNT_NOT_FOUND", "Account " + c.creditAccountId() + " not found"));
        Journal journal = existing != null ? existing
                : Journal.transfer(c.tenantId(), journalIds.get(), hold.paymentId(), hold.holdId(), debit.accountId(),
                        credit.accountId(), hold.amount());
        if (existing == null) {
            store.insertJournal(journal);
        }
        CorePort.CorePosting posting = viaCore(() -> core.postTransfer(c.key(), debit.coreAccountId(), credit.coreAccountId(),
                hold.amount(), hold.coreHoldId(), hold.paymentId()));
        Journal posted = journal.posted(posting.postingId(), clock.instant());
        store.markJournalPosted(posted);
        Hold captured = hold.captured();
        store.updateHoldStatus(captured);
        events.publish(c.tenantId(), "ledger.hold.captured.v1", hold.holdId(), c.correlationId(), holdEvent(captured));
        events.publish(c.tenantId(), "ledger.journal.posted.v1", posted.journalId(), c.correlationId(), Map.of(
                "journalId", posted.journalId(), "paymentId", posted.paymentId(), "coreReference", posting.postingId(),
                "debitAccountId", debit.accountId(), "creditAccountId", credit.accountId(),
                "amount", Map.of("currency", hold.amount().currency().getCurrencyCode(), "amountMinor", hold.amount().minorUnits())));
        return posted;
    }

    @Override
    public Hold release(ReleaseHold c) {
        Hold hold = store.hold(c.tenantId(), c.holdId())
                .orElseThrow(() -> new NotFound("HOLD_NOT_FOUND", "Hold " + c.holdId() + " not found"));
        if (hold.status() == HoldState.RELEASED || hold.status() == HoldState.EXPIRED) {
            return hold;
        }
        if (hold.status() == HoldState.CAPTURED) {
            throw new HoldConflict("Hold " + hold.holdId() + " is CAPTURED");
        }
        viaCore(() -> core.releaseHold(c.key(), hold.coreHoldId()));
        Hold released = hold.released();
        store.updateHoldStatus(released);
        events.publish(c.tenantId(), "ledger.hold.released.v1", hold.holdId(), c.correlationId(), holdEvent(released));
        return released;
    }

    @Override
    public Hold extend(ExtendHold c) {
        Hold hold = store.hold(c.tenantId(), c.holdId())
                .orElseThrow(() -> new NotFound("HOLD_NOT_FOUND", "Hold " + c.holdId() + " not found"));
        if (!hold.canTransition()) {
            throw new HoldConflict("Hold " + hold.holdId() + " is " + hold.status());
        }
        if (hold.isExpiredAt(clock.instant())) {
            throw new HoldConflict("Hold " + hold.holdId() + " has expired");
        }
        Hold extended = hold.extendedTo(c.expiresAt());
        store.extendHold(extended);
        events.publish(c.tenantId(), "ledger.hold.extended.v1", extended.holdId(), c.correlationId(), holdEvent(extended));
        return extended;
    }

    @Override
    public ReleaseByKeyResult releaseByKey(ReleaseByKey c) {
        Hold hold = store.holdByKey(c.tenantId(), c.holdKey()).orElse(null);
        if (hold == null) {
            return new ReleaseByKeyResult(c.holdKey(), "NOOP", null);
        }
        if (hold.status() == HoldState.CAPTURED) {
            throw new HoldConflict("Hold " + hold.holdId() + " is CAPTURED");
        }
        if (hold.status() == HoldState.RELEASED || hold.status() == HoldState.EXPIRED) {
            return new ReleaseByKeyResult(c.holdKey(), hold.status().name(), hold.holdId());
        }
        viaCore(() -> core.releaseHold(c.key(), hold.coreHoldId()));
        Hold released = hold.released();
        store.updateHoldStatus(released);
        events.publish(c.tenantId(), "ledger.hold.released.v1", hold.holdId(), c.correlationId(), holdEvent(released));
        return new ReleaseByKeyResult(c.holdKey(), released.status().name(), hold.holdId());
    }

    @Override
    public List<String> sweepExpired(String tenantId, String correlationId) {
        List<Hold> expired = store.expiredPlacedHolds(tenantId, clock.instant());
        List<String> swept = new ArrayList<>();
        for (Hold hold : expired) {
            viaCore(() -> core.releaseHold("sweep:" + hold.holdId(), hold.coreHoldId()));
            Hold marked = hold.expired();
            store.updateHoldStatus(marked);
            events.publish(tenantId, "ledger.hold.expired.v1", hold.holdId(), correlationId, holdEvent(marked));
            swept.add(hold.holdId());
        }
        return List.copyOf(swept);
    }

    @Override
    public List<AccountView> accountsOf(String tenantId, String partyId) {
        return store.accountsOfParty(tenantId, partyId).stream().map(this::view).toList();
    }

    @Override
    public AccountView balanceOf(String tenantId, String partyId, String accountId) {
        Account account = store.account(tenantId, accountId).filter(a -> a.partyId().equals(partyId))
                .orElseThrow(() -> new NotFound("ACCOUNT_NOT_FOUND", "Account " + accountId + " not found"));
        return view(account);
    }

    @Override
    public Account factsOf(String tenantId, String accountId) {
        return store.account(tenantId, accountId)
                .orElseThrow(() -> new NotFound("ACCOUNT_NOT_FOUND", "Account " + accountId + " not found"));
    }

    @Override
    public Journal journal(String tenantId, String journalId) {
        return store.journal(tenantId, journalId)
                .orElseThrow(() -> new NotFound("JOURNAL_NOT_FOUND", "Journal " + journalId + " not found"));
    }

    @Override
    public TenantPolicy policyOf(String tenantId) {
        return store.tenantPolicy(tenantId).orElseGet(() -> TenantPolicy.openDefault(tenantId));
    }

    @Override
    public TenantPolicy configure(ConfigureCobPolicy command) {
        TenantPolicy policy = new TenantPolicy(command.tenantId(), command.timeZone(), command.cobOpen(),
                command.cobStart(), command.cobEnd(), command.cobPolicy());
        store.upsertTenantPolicy(policy);
        return policy;
    }

    private AccountView view(Account account) {
        CorePort.CoreAccount core = viaCore(() -> this.core.getAccount(account.coreAccountId()));
        return new AccountView(account, core.balance(), core.availableBalance());
    }

    private <T> T viaCore(Supplier<T> call) {
        try {
            return call.get();
        } catch (CorePort.CoreUnavailableException e) {
            throw new CoreDown("The bank core is not available", e);
        } catch (CorePort.CoreRejectedException e) {
            if ("CORE_INSUFFICIENT_FUNDS".equals(e.code())) {
                throw new InsufficientFunds(e.getMessage());
            }
            throw e;
        }
    }

    private static Map<String, Object> holdEvent(Hold hold) {
        Money amount = hold.amount();
        return Map.of("holdId", hold.holdId(), "paymentId", hold.paymentId(), "accountId", hold.accountId(),
                "status", hold.status().name(),
                "amount", Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits()));
    }
}
