package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.ProxyLookup;
import java.time.Instant;

/** Store and confirm PayNow proxy lookups (W12). */
public interface ProxyLookupUseCase {

    record Create(
        String tenantId,
        String lookupId,
        String partyId,
        String proxyType,
        String proxyValue,
        String bankCode,
        String accountNumber,
        String payeeNameMasked,
        boolean onUs,
        Instant expiresAt
    ) {
    }

    ProxyLookup create(Create command);

    ProxyLookup get(String tenantId, String lookupId);

    ProxyLookup confirm(String tenantId, String lookupId);
}
