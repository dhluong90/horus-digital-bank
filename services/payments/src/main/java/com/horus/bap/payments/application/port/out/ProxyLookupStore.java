package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ProxyLookup;
import java.time.Instant;
import java.util.Optional;

public interface ProxyLookupStore {

    void insert(ProxyLookup lookup);

    Optional<ProxyLookup> find(String tenantId, String lookupId);

    Optional<ProxyLookup> findForUpdate(String tenantId, String lookupId);

    void update(ProxyLookup lookup);

    /** Replaces the hub's reference and the end of a confirmed lookup, nothing else (#701). The caller holds the row's lock. */
    void renew(String tenantId, String lookupId, String hubLookupId, Instant expiresAt);
}
