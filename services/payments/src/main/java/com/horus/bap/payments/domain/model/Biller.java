package com.horus.bap.payments.domain.model;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Registered biller and its ONUS or FAST settlement destination (W14). {@code kind} is {@code UTILITY} for a biller of the
 * bank's own directory, and {@code OWN_CARD} or {@code OWN_LOAN} for a biller the card or loan processor serves (D-087): there the
 * settlement account is the processor's, so no code branch decides where the money goes.
 *
 * @param referenceRegex the format a customer's reference must match
 * @param referenceCheck an extra check digit rule such as {@code LUHN}, or null; a rule this code does not know is skipped
 */
public record Biller(
    String tenantId,
    String billerCode,
    String billerName,
    SettlementMode settlementMode,
    String settlementAccountId,
    String settlementBankCode,
    String referenceRegex,
    BillerStatus status,
    String kind,
    String referenceCheck
) {

    public static final String UTILITY = "UTILITY";
    public static final String OWN_CARD = "OWN_CARD";
    public static final String OWN_LOAN = "OWN_LOAN";

    public Biller {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId is required");
        }
        if (billerCode == null || billerCode.isBlank()) {
            throw new IllegalArgumentException("billerCode is required");
        }
        if (billerName == null || billerName.isBlank()) {
            throw new IllegalArgumentException("billerName is required");
        }
        Objects.requireNonNull(settlementMode, "settlementMode");
        if (settlementAccountId == null || settlementAccountId.isBlank()) {
            throw new IllegalArgumentException("settlementAccountId is required");
        }
        if (settlementBankCode == null || settlementBankCode.isBlank()) {
            throw new IllegalArgumentException("settlementBankCode is required");
        }
        if (referenceRegex == null || referenceRegex.isBlank()) {
            throw new IllegalArgumentException("referenceRegex is required");
        }
        Objects.requireNonNull(status, "status");
        kind = kind == null || kind.isBlank() ? UTILITY : kind;
        referenceCheck = referenceCheck == null || referenceCheck.isBlank() ? null : referenceCheck;
    }

    /** Whether the reference fits the biller's format and check digit. Format only: it never asks the biller whether the account exists. */
    public boolean accepts(String reference) {
        if (reference == null || reference.isBlank()) {
            return false;
        }
        String ref = reference.trim();
        try {
            if (!Pattern.compile(referenceRegex).matcher(ref).matches()) {
                return false;
            }
        } catch (PatternSyntaxException e) {
            return false;
        }
        return referenceCheck == null || !"LUHN".equals(referenceCheck.toUpperCase(Locale.ROOT)) || luhn(ref);
    }

    private static boolean luhn(String digits) {
        int sum = 0;
        boolean second = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            char c = digits.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
            int d = c - '0';
            if (second) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            second = !second;
        }
        return digits.length() > 1 && sum % 10 == 0;
    }
}
