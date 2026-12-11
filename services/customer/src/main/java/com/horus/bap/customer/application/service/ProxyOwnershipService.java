package com.horus.bap.customer.application.service;

import com.horus.bap.customer.application.port.in.ProxyOwnershipUseCase;
import com.horus.bap.customer.application.port.out.PartyIdentifiers;
import com.horus.bap.customer.application.port.out.PartyIdentifiers.Held;

/** Compares the proxy the caller names with what the bank holds for the party; answers yes or no only. */
public class ProxyOwnershipService implements ProxyOwnershipUseCase {

    private final PartyIdentifiers identifiers;
    private final NricFingerprint fingerprint;

    public ProxyOwnershipService(PartyIdentifiers identifiers, NricFingerprint fingerprint) {
        this.identifiers = identifiers;
        this.fingerprint = fingerprint;
    }

    @Override
    public boolean owns(String tenantId, String partyId, String proxyType, String proxyValue) {
        Held held = identifiers.of(tenantId, partyId)
                .orElseThrow(() -> new NotFound("PARTY_NOT_FOUND", "Party " + partyId + " not found"));
        return switch (proxyType) {
            case "MOBILE" -> held.mobile() != null && held.mobile().equals(proxyValue.trim());
            case "NRIC" -> fingerprint.matches(tenantId, proxyValue, held.nricHmac());
            default -> false;
        };
    }
}
