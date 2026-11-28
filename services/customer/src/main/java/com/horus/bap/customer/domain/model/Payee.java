package com.horus.bap.customer.domain.model;

import java.time.Instant;

/** Saved beneficiary payee and cooling-off facts owned by customer domain (W18, W91a). */
public record Payee(String tenantId, String payeeId, String partyId, String name, String accountId,
                    String bankCode, String proxyType, String proxyValue, boolean thirdParty, Instant addedAt) {

    public Payee {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (payeeId == null || payeeId.isBlank()) {
            throw new IllegalArgumentException("payeeId must not be blank");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId must not be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
    }
}
