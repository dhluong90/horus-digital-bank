package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.Objects;

/** Per-party kill switch state and optimistic concurrency version (W19). */
public record PaymentControl(
    String tenantId,
    String partyId,
    boolean killSwitch,
    String killSwitchReason,
    Instant killSwitchActivatedAt,
    long version,
    Instant updatedAt
) {

    public PaymentControl {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId is required");
        }
    }

    public static PaymentControl empty(String tenantId, String partyId) {
        return new PaymentControl(tenantId, partyId, false, null, null, 0L, null);
    }

    public PaymentControl withKillSwitch(boolean active, String reason, Instant now) {
        Objects.requireNonNull(now, "now");
        String cleanReason = reason == null || reason.isBlank() ? null : reason.trim();
        return new PaymentControl(
            tenantId,
            partyId,
            active,
            active ? cleanReason : null,
            active ? now : null,
            version + 1,
            now
        );
    }
}
