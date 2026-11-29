package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.ProxyLookup;
import java.util.Optional;

public interface ProxyLookupStore {

    void insert(ProxyLookup lookup);

    Optional<ProxyLookup> find(String tenantId, String lookupId);

    Optional<ProxyLookup> findForUpdate(String tenantId, String lookupId);

    void update(ProxyLookup lookup);
}
