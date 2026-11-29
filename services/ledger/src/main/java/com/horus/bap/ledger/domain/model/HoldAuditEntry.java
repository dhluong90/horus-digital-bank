package com.horus.bap.ledger.domain.model;

import java.time.Instant;
import java.util.Objects;

/** Immutable audit trail entry for freeze hold placement and reviewed release. */
public record HoldAuditEntry(
        String tenantId,
        String auditId,
        String holdId,
        HoldType holdType,
        String action,
        String actor,
        String reason,
        Instant occurredAt
) {

    public HoldAuditEntry {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (auditId == null || auditId.isBlank()) {
            throw new IllegalArgumentException("auditId is required");
        }
        if (holdId == null || holdId.isBlank()) {
            throw new IllegalArgumentException("holdId is required");
        }
        Objects.requireNonNull(holdType, "holdType is required");
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action is required");
        }
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("actor is required");
        }
        Objects.requireNonNull(occurredAt, "occurredAt is required");
    }
}
