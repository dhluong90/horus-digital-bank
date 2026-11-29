package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.ProxyLookupStore;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import java.time.Clock;
import java.time.Instant;
import java.util.function.Supplier;

/** Stores PayNow proxy lookups and confirms each lookup at most once (W12). */
public class ProxyLookupService implements ProxyLookupUseCase {

    private final ProxyLookupStore store;
    private final Clock clock;
    private final Supplier<String> ids;

    public ProxyLookupService(ProxyLookupStore store, Clock clock, Supplier<String> ids) {
        this.store = store;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    public ProxyLookup create(Create c) {
        Instant now = clock.instant();
        String lookupId = (c.lookupId() == null || c.lookupId().isBlank())
            ? "pxl_" + ids.get()
            : c.lookupId().trim();
        if (store.find(c.tenantId(), lookupId).isPresent()) {
            throw new IllegalArgumentException("Proxy lookup " + lookupId + " already exists");
        }
        ProxyLookup lookup = ProxyLookup.create(
            c.tenantId(),
            lookupId,
            c.partyId(),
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
