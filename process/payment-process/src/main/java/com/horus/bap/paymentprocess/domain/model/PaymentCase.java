package com.horus.bap.paymentprocess.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What the customer asked for and where the process has got to. PENDING moves once to COMPLETED or REJECTED; a finished
 * case never changes. The tenant and the customer come from the caller's token, never from the request.
 */
public record PaymentCase(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                          String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                          CaseStatus status, String reasonCode, String reasonMessage, LimitDecision limitDecision, String instanceId,
                          String holdId, String journalId, Instant createdAt, Instant completedAt,
                          String stage, int profileVersion, Map<String, Integer> attempts, Map<String, String> reservations,
                          Map<String, Object> limit, Map<String, Object> reserve, Map<String, Object> screen,
                          String creditorBankCode, String creditorName, String payeeId, String proxyLookupId, String qrRef,
                          String deviceId, Instant opensAt, Map<String, String> attrs) {

    /** Keys of {@link #attrs}: what a case carries beyond the common fields, so a new payment type adds no column to every copy. */
    public static final String BILLER_CODE = "billerCode";
    public static final String BILL_REFERENCE = "billReference";
    /** An overseas payment (M6): the beneficiary's country, the hub route, the bank as screening reads it, the account masked, the quote. */
    public static final String OVERSEAS_COUNTRY = "overseasCountry";
    public static final String OVERSEAS_ROUTE = "overseasRoute";
    public static final String OVERSEAS_BANK = "overseasBank";
    /** The name check of a PayNow link abroad; absent for a beneficiary with an account. */
    public static final String OVERSEAS_LOOKUP = "overseasLookup";
    /** Prefix of one attribute per bank identifier (name, BIC, clearing code), each of which screening asks about. */
    public static final String OVERSEAS_BANK_ID_PREFIX = "overseasBankId.";
    public static final String OVERSEAS_ACCOUNT_MASKED = "overseasAccountMasked";
    public static final String OVERSEAS_QUOTE_ID = "overseasQuoteId";
    /** What the beneficiary receives, as {@code CUR:minor}: not personal data, shown on the confirmation. */
    public static final String OVERSEAS_CREDIT_AMOUNT = "overseasCreditAmount";
    /** The keyed digest the step-up is bound to (ADR-0014). Set once at accept; no update path changes it; never shown to the app. */
    public static final String OVERSEAS_CREDITOR_REF = "overseasCreditorRef";
    /** The whole overseas creditor as JSON: personal data, so the case store seals it and deletes it when the case ends. */
    public static final String OVERSEAS_PAYLOAD = "overseasPayload";

    public PaymentCase {
        if (amount.isNegative() || amount.isZero()) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (debtorAccountId.equals(creditorAccountId)) {
            throw new IllegalArgumentException("debtor and creditor account are the same");
        }
        creditorBankCode = creditorBankCode == null || creditorBankCode.isBlank() ? null : creditorBankCode;
        creditorName = creditorName == null || creditorName.isBlank() ? null : creditorName;
        stage = stage == null || stage.isBlank() ? "INITIATED" : stage;
        profileVersion = profileVersion <= 0 ? 1 : profileVersion;
        attempts = immutableCopy(attempts);
        reservations = immutableCopy(reservations);
        limit = immutableCopy(limit);
        reserve = immutableCopy(reserve);
        screen = immutableCopy(screen);
        deviceId = deviceId == null || deviceId.isBlank() ? null : deviceId;
        attrs = attrs == null ? Map.of() : Map.copyOf(attrs);
    }

    /** A case with no extra attributes: how every case was built before the biller payment (#310). */
    public PaymentCase(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                       String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                       CaseStatus status, String reasonCode, String reasonMessage, LimitDecision limitDecision, String instanceId,
                       String holdId, String journalId, Instant createdAt, Instant completedAt,
                       String stage, int profileVersion, Map<String, Integer> attempts, Map<String, String> reservations,
                       Map<String, Object> limit, Map<String, Object> reserve, Map<String, Object> screen,
                       String creditorBankCode, String creditorName, String payeeId, String proxyLookupId, String qrRef,
                       String deviceId, Instant opensAt) {
        this(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount, remittanceInformation,
                endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId, createdAt,
                completedAt, stage, profileVersion, attempts, reservations, limit, reserve, screen, creditorBankCode, creditorName,
                payeeId, proxyLookupId, qrRef, deviceId, opensAt, null);
    }

    /** A case with no device and no cooling-off end: how every case was built before the new-device cooling-off (#302). */
    public PaymentCase(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                       String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                       CaseStatus status, String reasonCode, String reasonMessage, LimitDecision limitDecision, String instanceId,
                       String holdId, String journalId, Instant createdAt, Instant completedAt,
                       String stage, int profileVersion, Map<String, Integer> attempts, Map<String, String> reservations,
                       Map<String, Object> limit, Map<String, Object> reserve, Map<String, Object> screen,
                       String creditorBankCode, String creditorName, String payeeId, String proxyLookupId, String qrRef) {
        this(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount, remittanceInformation,
                endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId, createdAt,
                completedAt, stage, profileVersion, attempts, reservations, limit, reserve, screen, creditorBankCode, creditorName,
                payeeId, proxyLookupId, qrRef, null, null);
    }

    public PaymentCase(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                       String creditorAccountId, Money amount, String remittanceInformation, String endToEndId, String uetr,
                       CaseStatus status, String reasonCode, String reasonMessage, LimitDecision limitDecision, String instanceId,
                       String holdId, String journalId, Instant createdAt, Instant completedAt) {
        this(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount, remittanceInformation,
                endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId, createdAt,
                completedAt, "INITIATED", 1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null, null, null, null, null);
    }

    /** A payment to an account of the payer at this bank. */
    public static PaymentCase open(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                   String creditorAccountId, Money amount, String remittanceInformation, String endToEndId,
                                   String uetr, Instant now) {
        return open(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, null, null, amount,
                remittanceInformation, endToEndId, uetr, now);
    }

    /**
     * A new pending case. For an account at another bank {@code creditorAccountId} is the account number as the customer typed
     * it, {@code creditorBankCode} the bank and {@code creditorName} the name the customer typed (no name enquiry yet).
     */
    public static PaymentCase open(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                   String creditorAccountId, String creditorBankCode, String creditorName, Money amount,
                                   String remittanceInformation, String endToEndId, String uetr, Instant now) {
        return open(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, creditorBankCode, creditorName,
                null, amount, remittanceInformation, endToEndId, uetr, now);
    }

    /** As above, for a payment to a saved payee: {@code payeeId} is the customer's payee record, passed on to payments. */
    public static PaymentCase open(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                   String creditorAccountId, String creditorBankCode, String creditorName, String payeeId, Money amount,
                                   String remittanceInformation, String endToEndId, String uetr, Instant now) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.PENDING, null, null, null, null, null, null, now, null,
                "INITIATED", 1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), creditorBankCode, creditorName, payeeId, null, null);
    }

    /**
     * A payment to a PayNow proxy or a scanned SGQR (#437). {@code proxyLookupId} is the customer's confirmed name check; {@code qrRef}
     * is the opaque reference to the scanned payload, which lives in the short-lived QrPayloadVault, never in the case.
     */
    public static PaymentCase openProxy(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                        String proxyLookupId, String qrRef, Money amount, String remittanceInformation,
                                        String endToEndId, String uetr, Instant now) {
        return openProxy(tenantId, paymentId, customerId, paymentType, debtorAccountId, proxyLookupId, qrRef, null, amount,
                remittanceInformation, endToEndId, uetr, now);
    }

    /** As above, for a payment to a saved PayNow payee: {@code payeeId} is the customer's payee record, passed on to payments. */
    public static PaymentCase openProxy(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                        String proxyLookupId, String qrRef, String payeeId, Money amount, String remittanceInformation,
                                        String endToEndId, String uetr, Instant now) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, null, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.PENDING, null, null, null, null, null, null, now, null,
                "INITIATED", 1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null, null, payeeId, proxyLookupId, qrRef);
    }

    /**
     * A payment to a biller (#310), including the bank's own card or loan. The destination is the biller's settlement account that
     * payments keeps; the case holds only the biller code and the customer's reference.
     */
    public static PaymentCase openBiller(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                         String billerCode, String billReference, Money amount, String remittanceInformation,
                                         String endToEndId, String uetr, Instant now) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, null, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.PENDING, null, null, null, null, null, null, now, null,
                "INITIATED", 1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null, null, null, null, null, null, null,
                Map.of(BILLER_CODE, billerCode, BILL_REFERENCE, billReference));
    }

    /**
     * A payment to an overseas beneficiary (M6, #334, #335). The beneficiary's name is {@code creditorName}, so screening and the case read
     * it where they read every creditor's name; there is no account id and no bank code, and the case says it is overseas by its country.
     * {@code payload} is the creditor as the order needs it, sealed by the case store.
     */
    public static PaymentCase openOverseas(String tenantId, String paymentId, String customerId, String paymentType, String debtorAccountId,
                                           String route, OverseasCreditor to, String payload, Money amount, String remittanceInformation,
                                           String endToEndId, String uetr, Instant now) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put(OVERSEAS_COUNTRY, to.country());
        attrs.put(OVERSEAS_ROUTE, route);
        attrs.put(OVERSEAS_BANK, to.bankLabel());
        if (to.proxyLookupId() != null) {
            attrs.put(OVERSEAS_LOOKUP, to.proxyLookupId());
        }
        to.bankIdentifiers().forEach((k, v) -> attrs.put(OVERSEAS_BANK_ID_PREFIX + k, v));
        attrs.put(OVERSEAS_ACCOUNT_MASKED, to.maskedAccount());
        attrs.put(OVERSEAS_QUOTE_ID, to.quoteId());
        attrs.put(OVERSEAS_CREDIT_AMOUNT, to.creditAmount().currency().getCurrencyCode() + ":" + to.creditAmount().minorUnits());
        attrs.put(OVERSEAS_PAYLOAD, payload);
        if (to.creditorRef() != null) {
            attrs.put(OVERSEAS_CREDITOR_REF, to.creditorRef());
        }
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, null, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.PENDING, null, null, null, null, null, null, now, null,
                "INITIATED", 1, Map.of(), Map.of(), Map.of(), Map.of(), Map.of(), null, to.beneficiaryName(), null, null, null,
                null, null, attrs);
    }

    /** True for a payment to an overseas beneficiary. */
    public boolean isOverseas() {
        return attrs.get(OVERSEAS_COUNTRY) != null;
    }

    public String overseasCountry() {
        return attrs.get(OVERSEAS_COUNTRY);
    }

    /** Every identifier of the overseas bank the customer gave, by field name; empty when none. */
    public Map<String, String> overseasBankIds() {
        Map<String, String> out = new LinkedHashMap<>();
        attrs.forEach((k, v) -> {
            if (k.startsWith(OVERSEAS_BANK_ID_PREFIX) && v != null && !v.isBlank()) {
                out.put(k.substring(OVERSEAS_BANK_ID_PREFIX.length()), v);
            }
        });
        return out;
    }

    /** The name check the payment is made on: its own, or the one of a PayNow link abroad; null when it has none. */
    public String nameCheckId() {
        return proxyLookupId != null ? proxyLookupId : attrs.get(OVERSEAS_LOOKUP);
    }

    public String overseasBank() {
        return attrs.get(OVERSEAS_BANK);
    }

    public String overseasAccountMasked() {
        return attrs.get(OVERSEAS_ACCOUNT_MASKED);
    }

    public String overseasQuoteId() {
        return attrs.get(OVERSEAS_QUOTE_ID);
    }

    /** What the beneficiary receives; null for any other payment. */
    public Money overseasCreditAmount() {
        String v = attrs.get(OVERSEAS_CREDIT_AMOUNT);
        if (v == null) {
            return null;
        }
        int colon = v.indexOf(':');
        return Money.ofMinor(v.substring(0, colon), Long.parseLong(v.substring(colon + 1)));
    }

    /** The digest the step-up of this overseas payment is bound to; null when none was made. For the BFF's binding read only. */
    public String overseasCreditorRef() {
        return attrs.get(OVERSEAS_CREDITOR_REF);
    }

    /** The overseas creditor as JSON; empty once the case has ended (it is deleted then) and for any other payment. */
    public String overseasPayload() {
        return attrs.get(OVERSEAS_PAYLOAD);
    }

    /** The device the customer paid from, as the verified token named it (#302). Kept for the audit and the cooling-off. */
    public PaymentCase withDevice(String device) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, device, opensAt, attrs);
    }

    /** The reference of the scanned QR payload, set when the payload is stored with the case. */
    public PaymentCase withQrRef(String ref) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, ref, deviceId, opensAt, attrs);
    }

    /** When payments open again for this customer, set on a payment the new-device cooling-off refused (#302). */
    public PaymentCase withOpensAt(Instant when) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, when, attrs);
    }

    /** The same case with attributes added; an existing key is replaced. */
    public PaymentCase withAttrs(Map<String, String> more) {
        for (String fixed : new String[] {OVERSEAS_CREDITOR_REF, OVERSEAS_QUOTE_ID, OVERSEAS_COUNTRY, OVERSEAS_PAYLOAD}) {
            if (attrs.containsKey(fixed) && more.containsKey(fixed) && !attrs.get(fixed).equals(more.get(fixed))) {
                // After accept the beneficiary, the quote and the digest are fixed: there is no path that changes them.
                throw new IllegalStateException("the overseas creditor of payment " + paymentId + " cannot change after accept");
            }
        }
        Map<String, String> merged = new LinkedHashMap<>(attrs);
        merged.putAll(more);
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, merged);
    }

    /** The biller to pay; empty unless this is a bill payment. */
    public String billerCode() {
        return attrs.get(BILLER_CODE);
    }

    /** When the payment runs and whether it repeats (#311, #312); empty for a payment made now. */
    public ScheduleSpec schedule() {
        return ScheduleSpec.fromAttrs(attrs);
    }

    /** The customer's reference with the biller or the card number: personal data, never printed. */
    public String billReference() {
        return attrs.get(BILL_REFERENCE);
    }

    public boolean isFinished() {
        return status != CaseStatus.PENDING;
    }

    public PaymentCase completed(String holdId, String journalId, Instant now) {
        requirePending();
        Map<String, String> nextReservations = new LinkedHashMap<>(reservations);
        if (holdId != null && !holdId.isBlank()) {
            nextReservations.put("holdId", holdId);
        }
        Map<String, Object> nextReserve = new LinkedHashMap<>(reserve);
        nextReserve.put("status", "CAPTURED");
        if (holdId != null) {
            nextReserve.put("holdId", holdId);
        }
        if (journalId != null) {
            nextReserve.put("journalId", journalId);
        }
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.COMPLETED, null, null, limitDecision, instanceId, holdId,
                journalId, createdAt, now, "COMPLETED", profileVersion, attempts, nextReservations, limit, nextReserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase rejected(String reasonCode, String reasonMessage, Instant now) {
        requirePending();
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, CaseStatus.REJECTED, reasonCode, reasonMessage, limitDecision, instanceId,
                null, null, createdAt, now, "REJECTED", profileVersion, attempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase withLimitDecision(LimitDecision decision) {
        Map<String, Integer> nextAttempts = new LinkedHashMap<>(attempts);
        nextAttempts.merge("pay-limits", 1, Integer::sum);
        Map<String, Object> nextLimit = new LinkedHashMap<>(limit);
        if (decision != null) {
            nextLimit.put("outcome", decision.outcome());
            nextLimit.put("ruleSet", decision.ruleSet());
            nextLimit.put("ruleVersion", decision.ruleSetVersion());
            if (decision.ruleId() != null) {
                nextLimit.put("ruleId", decision.ruleId());
            }
        }
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, decision, instanceId, holdId, journalId,
                createdAt, completedAt, "LIMITS", profileVersion, nextAttempts, reservations, nextLimit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase withStage(String nextStage) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, nextStage, profileVersion, attempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase bumpAttempt(String subprocess) {
        Map<String, Integer> nextAttempts = new LinkedHashMap<>(attempts);
        nextAttempts.merge(subprocess, 1, Integer::sum);
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, nextAttempts, reservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase withReservation(String key, String value) {
        Map<String, String> nextReservations = new LinkedHashMap<>(reservations);
        if (value == null) {
            nextReservations.remove(key);
        } else {
            nextReservations.put(key, value);
        }
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, nextReservations, limit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase withLimit(Map<String, Object> nextLimit) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, nextLimit, reserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase withReserve(Map<String, Object> nextReserve) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, limit, nextReserve, screen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    public PaymentCase withScreen(Map<String, Object> nextScreen) {
        return new PaymentCase(tenantId, paymentId, customerId, paymentType, debtorAccountId, creditorAccountId, amount,
                remittanceInformation, endToEndId, uetr, status, reasonCode, reasonMessage, limitDecision, instanceId, holdId, journalId,
                createdAt, completedAt, stage, profileVersion, attempts, reservations, limit, reserve, nextScreen,
                creditorBankCode, creditorName, payeeId, proxyLookupId, qrRef, deviceId, opensAt, attrs);
    }

    /** The creditor account number and the typed name appear masked only, so a case never prints them in a log. */
    @Override
    public String toString() {
        String creditor = isOverseas() ? attrs.get(OVERSEAS_ACCOUNT_MASKED)
                : creditorBankCode == null ? creditorAccountId : ExternalCreditor.maskAccountNumber(creditorAccountId);
        return "PaymentCase[tenantId=" + tenantId + ", paymentId=" + paymentId + ", paymentType=" + paymentType + ", status=" + status
                + ", stage=" + stage + ", debtorAccountId=" + debtorAccountId + ", creditorAccountId=" + creditor + ", creditorBankCode="
                + creditorBankCode + ", creditorName=" + (creditorName == null ? null : ExternalCreditor.maskName(creditorName))
                + ", amount=" + amount + ", reasonCode=" + reasonCode + ", proxyLookupId=" + proxyLookupId + ", qrRef=" + (qrRef == null ? null : "****") + "]";
    }

    private void requirePending() {
        if (isFinished()) {
            throw new IllegalStateException("payment " + paymentId + " is " + status);
        }
    }

    private static <K, V> Map<K, V> immutableCopy(Map<K, V> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }
}
