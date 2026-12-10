package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Resolved PayNow proxy lookup record that must be confirmed once before payment execution (W12).
 * {@code method} is the profile method of a resolve-mode lookup; it is null for a record-mode lookup, whose payee fields the caller
 * asserted, so such a lookup never counts as a name check (#364).
 */
public record ProxyLookup(
    String tenantId,
    String lookupId,
    String partyId,
    String method,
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

    /** Whether an order of a party may use this lookup, and whether it counts as that order's name check (#364). */
    public enum Usability {
        USABLE,
        /** The lookup belongs to another party, or to none. */
        OTHER_PARTY,
        /** The order needs a name check and this lookup is not a confirmed resolve-mode lookup. */
        NOT_A_NAME_CHECK
    }

    public static ProxyLookup create(
        String tenantId,
        String lookupId,
        String partyId,
        String method,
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
            blankToNull(method),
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

    /** A record-mode lookup stores fields its caller asserted; it never satisfies {@code nameCheck: REQUIRED}. */
    public boolean isRecordMode() {
        return method == null;
    }

    /**
     * Binds the lookup to the party that made it: an order of another party cannot use it, and a record-mode, unconfirmed or
     * expired lookup does not count where the payment type requires a name check.
     */
    public Usability usableFor(String orderPartyId, boolean nameCheckRequired, Instant now) {
        if (partyId == null || orderPartyId == null || !partyId.equals(orderPartyId.trim())) {
            return Usability.OTHER_PARTY;
        }
        if (nameCheckRequired && (isRecordMode() || status != ProxyLookupStatus.CONFIRMED || !now.isBefore(expiresAt))) {
            return Usability.NOT_A_NAME_CHECK;
        }
        return Usability.USABLE;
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
                tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber,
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
            tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber,
            payeeNameMasked, onUs, ProxyLookupStatus.CONFIRMED, expiresAt, createdAt, now
        );
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
