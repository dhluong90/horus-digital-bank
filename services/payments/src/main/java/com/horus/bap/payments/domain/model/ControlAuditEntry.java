package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.Objects;

/** Immutable audit entry for kill-switch and operator block changes (W19). */
public record ControlAuditEntry(
    String tenantId,
    String auditId,
    ControlKind controlKind,
    String subjectId,
    String partyId,
    String action,
    String actor,
    String reason,
    Instant occurredAt
) {

    public ControlAuditEntry {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (auditId == null || auditId.isBlank()) {
            throw new IllegalArgumentException("auditId is required");
        }
        Objects.requireNonNull(controlKind, "controlKind");
        if (subjectId == null || subjectId.isBlank()) {
            throw new IllegalArgumentException("subjectId is required");
        }
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("action is required");
        }
        if (actor == null || actor.isBlank()) {
            throw new IllegalArgumentException("actor is required");
        }
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
