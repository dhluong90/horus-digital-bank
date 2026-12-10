package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.ProxyLookupBudget;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.function.Supplier;

/**
 * Stores PayNow proxy lookups and confirms each lookup at most once (W12), with the lookup controls of #364: the per-party budget,
 * the configured validity and the binding of a lookup to its party.
 */
public class ProxyLookupService implements ProxyLookupUseCase {

    private final ProxyLookupStore store;
    private final ProxyLookupBudget budget;
    private final ProxyLookupPolicy policy;
    private final Clock clock;
    private final Supplier<String> ids;

    public ProxyLookupService(ProxyLookupStore store, ProxyLookupBudget budget, ProxyLookupPolicy policy, Clock clock,
                              Supplier<String> ids) {
        this.store = store;
        this.budget = budget;
        this.policy = policy;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public void spendLookupBudget(String tenantId, String partyId) {
        Instant now = clock.instant();
        int used = budget.recordAttempt(tenantId, partyId.trim(), policy.windowStart(now));
        if (used > policy.maxLookups()) {
            throw new ProxyLookupRateLimited(policy.secondsToWindowEnd(now));
        }
    }

    @Override
    public Instant defaultExpiry() {
        return clock.instant().plus(policy.validity());
    }

    @Override
    public ProxyLookup requireUsable(String tenantId, String lookupId, String orderPartyId, boolean nameCheckRequired) {
        ProxyLookup lookup = store.find(tenantId, lookupId).orElseThrow(ProxyLookupMismatch::new);
        return switch (lookup.usableFor(orderPartyId, nameCheckRequired, clock.instant())) {
            case USABLE -> lookup;
            case OTHER_PARTY -> throw new ProxyLookupMismatch();
            case NOT_A_NAME_CHECK -> throw new NameCheckRequired();
        };
    }

    @Override
    public ProxyLookup create(Create c) {
        Instant now = clock.instant();
        String lookupId = (c.lookupId() == null || c.lookupId().isBlank())
            ? "pxl_" + ids.get()
            : c.lookupId().trim();
        if (store.find(c.tenantId(), lookupId).isPresent()) {
            throw new IllegalArgumentException("A proxy lookup with this id already exists");
        }
        ProxyLookup lookup = ProxyLookup.create(
            c.tenantId(),
            lookupId,
            c.partyId(),
            c.method(),
            c.proxyType(),
            c.proxyValue(),
            c.bankCode(),
            c.accountNumber(),
            c.payeeNameMasked(),
            c.onUs(),
            c.expiresAt(),
            now
        );
        store.insert(lookup);
        return lookup;
    }

    @Override
    public ProxyLookup get(String tenantId, String lookupId) {
        return store.find(tenantId, lookupId)
            .map(lookup -> lookup.withEffectiveStatus(clock.instant()))
            .orElseThrow(() -> new ProxyLookupNotFound(lookupId));
    }

    @Override
    public ProxyLookup confirm(String tenantId, String lookupId) {
        Instant now = clock.instant();
        ProxyLookup existing = store.findForUpdate(tenantId, lookupId)
            .orElseThrow(() -> new ProxyLookupNotFound(lookupId));
        if (existing.status() == ProxyLookupStatus.CONFIRMED) {
            throw new ProxyLookupAlreadyConfirmed(lookupId);
        }
        if (existing.isExpiredAt(now)) {
            throw new ProxyLookupExpired(lookupId);
        }
        ProxyLookup confirmed = existing.confirm(now);
        store.update(confirmed);
        return confirmed;
    }
}
