package com.horus.bap.paymenthubacl.domain.model;

import java.util.Map;

/**
 * Canonical HORUS reason codes from ISO 20022 codes, the table in section 1 of {@code acl-contracts.md}. A code with no
 * row maps to {@code UNMAPPED}.
 */
public final class ReasonCodes {

    public static final String UNMAPPED = "UNMAPPED";
    public static final String NOT_RECEIVED_BY_HUB = "NOT_RECEIVED_BY_HUB";
    public static final String VALID_UNTIL_PASSED = "VALID_UNTIL_PASSED";

    private static final Map<String, String> FROM_ISO = Map.ofEntries(
            Map.entry("AC01", "CREDITOR_ACCOUNT_INVALID"), Map.entry("AC03", "CREDITOR_ACCOUNT_INVALID"),
            Map.entry("AC04", "CREDITOR_ACCOUNT_CLOSED"), Map.entry("AC06", "ACCOUNT_BLOCKED"),
            Map.entry("AG01", "TRANSACTION_FORBIDDEN"), Map.entry("AM04", "INSUFFICIENT_FUNDS"),
            Map.entry("AM02", "AMOUNT_NOT_ALLOWED"), Map.entry("AM14", "LIMIT_EXCEEDED"),
            Map.entry("AM05", "DUPLICATE_PAYMENT"), Map.entry("DUPL", "DUPLICATE_PAYMENT"),
            Map.entry("RC01", "BANK_CODE_INVALID"), Map.entry("RC04", "BANK_CODE_INVALID"),
            Map.entry("BE04", "CREDITOR_ADDRESS_MISSING"), Map.entry("BE01", "NAME_MISMATCH"), Map.entry("DT01", "INVALID_DATE"),
            Map.entry("FF01", "INVALID_MESSAGE"), Map.entry("RR04", "REGULATORY_REASON"),
            Map.entry("AB01", "CREDITOR_AGENT_TIMEOUT"), Map.entry("AB05", "CREDITOR_AGENT_TIMEOUT"),
            Map.entry("AB06", "CREDITOR_AGENT_TIMEOUT"), Map.entry("AB08", "CREDITOR_AGENT_OFFLINE"),
            Map.entry("FRAD", "FRAUD_SUSPECTED"), Map.entry("FR01", "FRAUD_SUSPECTED"),
            Map.entry("CUST", "REQUESTED_BY_CUSTOMER"), Map.entry("TECH", "TECHNICAL_PROBLEM"),
            Map.entry("MS03", "TECHNICAL_PROBLEM"), Map.entry("NARR", "NOT_SPECIFIED"), Map.entry("MS02", "NOT_SPECIFIED"));

    private ReasonCodes() {
    }

    /** The canonical code for an ISO 20022 code, or null when there is no code. */
    public static String canonical(String isoReasonCode) {
        if (isoReasonCode == null || isoReasonCode.isBlank()) {
            return null;
        }
        return FROM_ISO.getOrDefault(isoReasonCode, UNMAPPED);
    }
}
