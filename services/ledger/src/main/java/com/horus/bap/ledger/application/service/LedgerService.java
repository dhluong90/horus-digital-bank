package com.horus.bap.ledger.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.application.port.in.AccountQuery;
import com.horus.bap.ledger.application.port.in.HoldUseCase;
import com.horus.bap.ledger.application.port.in.PostingSchemeUseCase;
import com.horus.bap.ledger.application.port.in.TenantPolicyUseCase;
import com.horus.bap.ledger.application.port.out.CorePort;
import com.horus.bap.ledger.application.port.out.EventPublisher;
import com.horus.bap.ledger.application.port.out.LedgerStore;
import com.horus.bap.ledger.domain.model.Account;
import com.horus.bap.ledger.domain.model.Hold;
import com.horus.bap.ledger.domain.model.HoldState;
import com.horus.bap.ledger.domain.model.Journal;
import com.horus.bap.ledger.domain.model.PostingScheme;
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
public class LedgerService implements HoldUseCase, AccountQuery, TenantPolicyUseCase, PostingSchemeUseCase {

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
        return postWithHold(c.tenantId(), c.key(), c.holdId(), c.creditAccountId(), c.scheme(), null, c.correlationId());
    }

    @Override
    public Journal post(PostJournal c) {
        if (c.holdId() != null && !c.holdId().isBlank()) {
            return postWithHold(c.tenantId(), c.key(), c.holdId(), c.creditAccountId(), c.postingScheme(), c.amount(), c.correlationId());
        }
        if (c.amount() == null || c.amount().minorUnits() <= 0) {
            throw new InvalidPostingRequest("amount", "must be positive");
        }
        return executePosting(c.tenantId(), c.key(), c.paymentId(), null, c.postingScheme(),
                c.debitAccountId(), c.creditAccountId(), c.amount(), c.correlationId());
    }

    private Journal postWithHold(String tenantId, String key, String holdId, String creditAccountId, String scheme,
                                 Money explicitAmount, String correlationId) {
        Hold hold = store.hold(tenantId, holdId)
                .orElseThrow(() -> new NotFound("HOLD_NOT_FOUND", "Hold " + holdId + " not found"));
        Journal existing = store.journalOfHold(tenantId, hold.holdId()).orElse(null);
        if (hold.status() == HoldState.CAPTURED && existing != null && existing.isPosted()) {
            return existing;
        }
        if (!hold.canTransition()) {
            throw new HoldConflict("Hold " + hold.holdId() + " is " + hold.status());
        }
        if (explicitAmount != null && !explicitAmount.equals(hold.amount())) {
            throw new InvalidPostingRequest("amount", "must match held amount");
        }
        return executePosting(tenantId, key, hold.paymentId(), hold, scheme,
                hold.accountId(), creditAccountId, hold.amount(), correlationId);
    }

    private Journal executePosting(String tenantId, String key, String paymentId, Hold hold, String requestedScheme,
                                   String debitAccountId, String creditAccountId, Money amount, String correlationId) {
        String schemeName = (requestedScheme == null || requestedScheme.isBlank()) ? "ONUS_TRANSFER" : requestedScheme;
        PostingScheme mapping = store.postingScheme(tenantId, schemeName)
                .orElseThrow(() -> new UnmappedPostingScheme(schemeName, tenantId));
        ResolvedLeg debit = resolveLeg(tenantId, debitAccountId, mapping.debitCoreAccountId(), "debitAccountId");
        ResolvedLeg credit = resolveLeg(tenantId, creditAccountId, mapping.creditCoreAccountId(), "creditAccountId");
        if (debit.ledgerAccountId().equals(credit.ledgerAccountId())) {
            throw new InvalidPostingRequest("creditAccountId", "debit and credit account must differ");
        }
        Journal existing = hold == null ? null : store.journalOfHold(tenantId, hold.holdId()).orElse(null);
        Journal journal = existing != null ? existing
                : Journal.transfer(tenantId, journalIds.get(), paymentId, hold == null ? null : hold.holdId(),
                        mapping.scheme(), debit.ledgerAccountId(), mapping.debitGlCode(),
                        credit.ledgerAccountId(), mapping.creditGlCode(), amount);
        if (existing == null) {
            store.insertJournal(journal);
        }
        String coreHoldId = hold == null ? null : hold.coreHoldId();
        CorePort.CorePosting posting = viaCore(() -> core.postTransfer(
                key, debit.coreAccountId(), credit.coreAccountId(), amount, coreHoldId, paymentId));
        Journal posted = journal.posted(posting.postingId(), clock.instant());
        store.markJournalPosted(posted);
        if (hold != null) {
            Hold captured = hold.captured();
            store.updateHoldStatus(captured);
            events.publish(tenantId, "ledger.hold.captured.v1", hold.holdId(), correlationId, holdEvent(captured));
        }
        events.publish(tenantId, "ledger.journal.posted.v1", posted.journalId(), correlationId, Map.of(
                "journalId", posted.journalId(), "paymentId", posted.paymentId(), "postingScheme", posted.postingScheme(),
                "coreReference", posting.postingId(),
                "debitAccountId", debit.ledgerAccountId(), "debitGlCode", mapping.debitGlCode(),
                "creditAccountId", credit.ledgerAccountId(), "creditGlCode", mapping.creditGlCode(),
                "amount", Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits())));
        return posted;
    }

    private ResolvedLeg resolveLeg(String tenantId, String requestedAccountId, String mappedCoreAccountId, String field) {
        if (requestedAccountId != null && !requestedAccountId.isBlank()) {
            Account account = store.account(tenantId, requestedAccountId)
                    .orElseThrow(() -> new NotFound("ACCOUNT_NOT_FOUND", "Account " + requestedAccountId + " not found"));
            return new ResolvedLeg(account.accountId(), account.coreAccountId());
        }
        if (mappedCoreAccountId != null && !mappedCoreAccountId.isBlank()) {
            return new ResolvedLeg(mappedCoreAccountId, mappedCoreAccountId);
        }
        throw new InvalidPostingRequest(field, "is required for posting scheme");
    }

    private record ResolvedLeg(String ledgerAccountId, String coreAccountId) {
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

    @Override
    public List<PostingScheme> schemesOf(String tenantId) {
        return store.postingSchemes(tenantId);
    }

    @Override
    public PostingScheme configure(ConfigurePostingScheme command) {
        PostingScheme scheme = new PostingScheme(command.tenantId(), command.scheme(), command.debitGlCode(),
                command.creditGlCode(), command.debitCoreAccountId(), command.creditCoreAccountId());
        store.upsertPostingScheme(scheme);
        return scheme;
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
