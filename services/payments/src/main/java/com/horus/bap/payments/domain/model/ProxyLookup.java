package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Resolved PayNow proxy lookup record that must be confirmed once before payment execution (W12).
 */
public record ProxyLookup(
    String tenantId,
    String lookupId,
    String partyId,
    String proxyType,
    String proxyValue,
    String bankCode,
    String accountNumber,
    String payeeNameMasked,
    boolean onUs,
    ProxyLookupStatus status,
    Instant expiresAt,
    Instant createdAt,
    Instant confirmedAt
) {

    public ProxyLookup {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (lookupId == null || lookupId.isBlank()) {
            throw new IllegalArgumentException("lookupId is required");
        }
        if (proxyType == null || proxyType.isBlank()) {
            throw new IllegalArgumentException("proxyType is required");
        }
        if (proxyValue == null || proxyValue.isBlank()) {
            throw new IllegalArgumentException("proxyValue is required");
        }
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public static ProxyLookup create(
        String tenantId,
        String lookupId,
        String partyId,
        String proxyType,
        String proxyValue,
        String bankCode,
        String accountNumber,
        String payeeNameMasked,
        boolean onUs,
        Instant expiresAt,
        Instant now
    ) {
        if (!expiresAt.isAfter(now)) {
            throw new IllegalArgumentException("expiresAt must be in the future");
        }
        return new ProxyLookup(
            tenantId.trim(),
            lookupId.trim(),
            blankToNull(partyId),
            proxyType.trim(),
            proxyValue.trim(),
            blankToNull(bankCode),
            blankToNull(accountNumber),
            blankToNull(payeeNameMasked),
            onUs,
            ProxyLookupStatus.PENDING,
            expiresAt,
            now,
            null
        );
    }

    public boolean isExpiredAt(Instant now) {
        return status == ProxyLookupStatus.EXPIRED
            || (status == ProxyLookupStatus.PENDING && !now.isBefore(expiresAt));
    }

    public ProxyLookupStatus effectiveStatus(Instant now) {
        return status == ProxyLookupStatus.PENDING && !now.isBefore(expiresAt)
            ? ProxyLookupStatus.EXPIRED
            : status;
    }

    public ProxyLookup withEffectiveStatus(Instant now) {
        ProxyLookupStatus effective = effectiveStatus(now);
        return effective == status
            ? this
            : new ProxyLookup(
                tenantId, lookupId, partyId, proxyType, proxyValue, bankCode, accountNumber,
                payeeNameMasked, onUs, effective, expiresAt, createdAt, confirmedAt
            );
    }

    public ProxyLookup confirm(Instant now) {
        if (status == ProxyLookupStatus.CONFIRMED) {
            throw new IllegalStateException("Proxy lookup " + lookupId + " is already confirmed");
        }
        if (isExpiredAt(now)) {
            throw new IllegalStateException("Proxy lookup " + lookupId + " has expired");
        }
        return new ProxyLookup(
            tenantId, lookupId, partyId, proxyType, proxyValue, bankCode, accountNumber,
            payeeNameMasked, onUs, ProxyLookupStatus.CONFIRMED, expiresAt, createdAt, now
        );
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
