package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.ProxyOwnershipUseCase;
import com.horus.bap.customer.application.port.out.PartyIdentifiers;
import com.horus.bap.customer.application.port.out.PartyIdentifiers.Held;
import java.util.Locale;

/** Compares the proxy the caller names with what the bank holds for the party; answers yes or no only. */
public class ProxyOwnershipService implements ProxyOwnershipUseCase {

    private final PartyIdentifiers identifiers;

    public ProxyOwnershipService(PartyIdentifiers identifiers) {
        this.identifiers = identifiers;
    }

    @Override
    public boolean owns(String tenantId, String partyId, String proxyType, String proxyValue) {
        Held held = identifiers.of(tenantId, partyId)
                .orElseThrow(() -> new NotFound("PARTY_NOT_FOUND", "Party " + partyId + " not found"));
        return switch (proxyType) {
            case "MOBILE" -> held.mobile() != null && held.mobile().equals(proxyValue.trim());
            case "NRIC" -> held.nric() != null && held.nric().equalsIgnoreCase(proxyValue.trim().toUpperCase(Locale.ROOT));
            default -> false;
        };
    }
}
