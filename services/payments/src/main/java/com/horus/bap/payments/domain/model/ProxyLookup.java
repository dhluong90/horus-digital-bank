package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.Objects;

/**
 * Resolved PayNow proxy lookup record that must be confirmed once before payment execution (W12).
 * {@code method} is the profile method of a resolve-mode lookup; it is null for a record-mode lookup, whose payee fields the caller
 * asserted, so such a lookup never counts as a name check (#364). {@code hubLookupId} is the hub's own reference for the resolved
 * destination; it never leaves {@code payments} except in the submission to the hub (#292).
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
    Instant confirmedAt,
    String hubLookupId,
    QrFacts qr,
    String payeeNameRegistered
) {

    /** A lookup with no registered name (record mode, or made before the hub returned one). */
    public ProxyLookup(String tenantId, String lookupId, String partyId, String method, String proxyType, String proxyValue,
                       String bankCode, String accountNumber, String payeeNameMasked, boolean onUs, ProxyLookupStatus status,
                       Instant expiresAt, Instant createdAt, Instant confirmedAt, String hubLookupId, QrFacts qr) {
        this(tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs, status,
            expiresAt, createdAt, confirmedAt, hubLookupId, qr, null);
    }

    /** A lookup that did not come from a QR payload. */
    public ProxyLookup(String tenantId, String lookupId, String partyId, String method, String proxyType, String proxyValue,
                       String bankCode, String accountNumber, String payeeNameMasked, boolean onUs, ProxyLookupStatus status,
                       Instant expiresAt, Instant createdAt, Instant confirmedAt, String hubLookupId) {
        this(tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs, status,
            expiresAt, createdAt, confirmedAt, hubLookupId, null);
    }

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
        Instant now,
        String hubLookupId
    ) {
        return create(tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs,
            expiresAt, now, hubLookupId, null);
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
        Instant now,
        String hubLookupId,
        QrFacts qr
    ) {
        return create(tenantId, lookupId, partyId, method, proxyType, proxyValue, bankCode, accountNumber, payeeNameMasked, onUs,
            expiresAt, now, hubLookupId, qr, null);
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
        Instant now,
        String hubLookupId,
        QrFacts qr,
        String payeeNameRegistered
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
            null,
            blankToNull(hubLookupId),
            qr,
            blankToNull(payeeNameRegistered)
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
        return usableFor(orderPartyId, nameCheckRequired, nameCheckRequired, now);
    }

    /**
     * As {@link #usableFor(String, boolean, Instant)}, with the confirmation checked separately: an order is created before the
     * Process layer confirms the lookup, and must hold a confirmed one only when it is handed to the hub (#292).
     */
    public Usability usableFor(String orderPartyId, boolean nameCheckRequired, boolean confirmedRequired, Instant now) {
        if (partyId == null || orderPartyId == null || !partyId.equals(orderPartyId.trim())) {
            return Usability.OTHER_PARTY;
        }
        if (nameCheckRequired && (isRecordMode() || !now.isBefore(expiresAt))) {
            return Usability.NOT_A_NAME_CHECK;
        }
        if (confirmedRequired && status != ProxyLookupStatus.CONFIRMED) {
            return Usability.NOT_A_NAME_CHECK;
        }
        return Usability.USABLE;
    }

    /**
     * A name check that can be renewed (#701): the hub resolved it from a typed proxy and the customer confirmed it. A scanned QR and a
     * record-mode lookup are never renewed.
     */
    public boolean confirmedAtTheHub() {
        return !isRecordMode() && hubLookupId != null && qr == null && status == ProxyLookupStatus.CONFIRMED;
    }

    /** Whether this lookup kept everything a later answer of the hub is compared with. */
    public boolean comparable() {
        return comparable(payeeNameRegistered, bankCode, payeeNameMasked);
    }

    /** A full name that is there and not masked (no star, and not the masked name itself, whatever sign hides it), a bank, and a masked name. */
    public static boolean comparable(String registeredName, String bankCode, String maskedName) {
        return registeredName != null && !registeredName.isBlank() && registeredName.indexOf('*') < 0
            && bankCode != null && !bankCode.isBlank() && maskedName != null && !maskedName.isBlank()
            && !oneSpaced(registeredName).equalsIgnoreCase(oneSpaced(maskedName));
    }

    /** The same payee: full name (only case and repeated spaces may differ), bank and masked name. A missing value is never the same. */
    public boolean samePayee(String registeredName, String otherBankCode, String maskedName) {
        return comparable() && comparable(registeredName, otherBankCode, maskedName)
            && oneSpaced(payeeNameRegistered).equalsIgnoreCase(oneSpaced(registeredName))
            && bankCode.equals(otherBankCode.trim()) && payeeNameMasked.equals(maskedName.trim());
    }

    private static String oneSpaced(String name) {
        return name.strip().replaceAll("\\s+", " ");
    }

    /** The proxy value with all but its last four characters hidden, for a resolve-mode response. */
    public String maskedProxyValue() {
        int keep = Math.min(4, proxyValue.length() / 2);
        return "*".repeat(proxyValue.length() - keep) + proxyValue.substring(proxyValue.length() - keep);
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
                payeeNameMasked, onUs, effective, expiresAt, createdAt, confirmedAt, hubLookupId, qr, payeeNameRegistered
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
            payeeNameMasked, onUs, ProxyLookupStatus.CONFIRMED, expiresAt, createdAt, now, hubLookupId, qr, payeeNameRegistered
        );
    }

    /** Never prints the registered name: a record's default text would put it in a log line. */
    @Override
    public String toString() {
        return "ProxyLookup[lookupId=" + lookupId + ", status=" + status + ", proxyType=" + proxyType + "]";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
