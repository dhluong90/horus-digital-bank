package com.horus.bap.paymentsbff.domain.model;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The fixed words for the reasons a PayNow or QR payment is refused (#437). The upstream text is never shown: it could carry what the
 * customer scanned or typed. A code not on this list, and every fraud, sanctions, AML, regulatory or blocked-account code, gets the generic text: naming the cause would tip the customer off.
 */
public final class RefusalWording {

    private static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("QR_AMOUNT_MISMATCH", "This QR fixes the amount. Pay the amount shown."),
            Map.entry("QR_REFERENCE_MISMATCH", "This QR fixes the reference. Pay with the reference shown."),
            Map.entry("QR_EXPIRED", "This QR has expired. Ask for a new one."),
            Map.entry("QR_PAYLOAD_INVALID", "This QR cannot be read."),
            Map.entry("QR_PROXY_TYPE_UNSUPPORTED", "This QR type is not supported. Pay another way."),
            Map.entry("PROXY_LOOKUP_MISMATCH", "The name no longer matches. Nothing was sent. Check the name again."),
            Map.entry("PROXY_LOOKUP_EXPIRED", "The name check timed out. Nothing was sent. Check the name again."),
            Map.entry("NAME_CHECK_REQUIRED", "Check the name before you pay."),
            Map.entry("NAME_MISMATCH", "The name does not match the account. No money moved. Check the name and try again."),
            Map.entry("LIMIT_EXCEEDED", "This payment is over your limit. No money moved. Lower the amount or change your limit in Settings."),
            Map.entry("INSUFFICIENT_FUNDS", "There is not enough money in the account. No money moved. Lower the amount or add funds."),
            Map.entry("NEW_PAYEE_CAP_EXCEEDED", "This payment is over the cap for a new payee. No money moved. Lower the amount or try again later."),
            Map.entry("STEP_UP_EXPIRED", "The confirmation timed out. No money moved. Start the payment again."),
            Map.entry("STEP_UP_ATTEMPTS_EXCEEDED", "Too many wrong confirmations. No money moved. Start the payment again."),
            Map.entry("CREDITOR_ACCOUNT_CLOSED", "The receiving account is closed. No money moved. Check the details with the person you are paying."),
            Map.entry("CREDITOR_ACCOUNT_INVALID", "The receiving account details are not valid. No money moved. Check the account number and try again."));

    /** Shown for any code without fixed wording. Never names the cause. */
    public static final String GENERIC = "The payment could not be completed. No money moved. Please contact us if you need help.";

    /** The one neutral code the customer channel sees for a fraud, sanctions, AML or regulatory refusal. */
    public static final String DECLINED = "PAYMENT_DECLINED";

    private static final List<String> SENSITIVE = List.of("FRAUD", "SANCTION", "AML", "REGULATORY", "WATCHLIST", "SCAM", "TERROR");

    private RefusalWording() {
    }

    /** The customer message for a refusal code: fixed wording, else the generic text. Never the raw code or upstream text. */
    public static String forCustomer(String reasonCode) {
        return of(reasonCode).orElse(GENERIC);
    }

    /** True for a code that must never reach the customer: it would tip them off. */
    public static boolean isSensitive(String reasonCode) {
        return reasonCode != null && SENSITIVE.stream().anyMatch(reasonCode::contains);
    }

    /** The code the customer channel may see: the neutral {@link #DECLINED} for a sensitive code, else the code itself. */
    public static String publicCode(String reasonCode) {
        return isSensitive(reasonCode) ? DECLINED : reasonCode;
    }

    public static Optional<String> of(String reasonCode) {
        return Optional.ofNullable(reasonCode == null ? null : WORDS.get(reasonCode));
    }
}
