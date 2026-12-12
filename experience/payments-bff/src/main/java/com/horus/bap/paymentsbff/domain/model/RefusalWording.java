package com.horus.bap.paymentsbff.domain.model;

import java.util.Set;
import java.util.Map;
import java.util.Optional;

/**
 * The fixed words for the reasons a PayNow or QR payment is refused (#437). The upstream text is never shown: it could carry what the
 * customer scanned or typed. The customer sees a refusal code only if it is a key of this list; every other code is shown as
 * {@link #DECLINED} with the generic text, so a new or oddly cased code name cannot tip the customer off. The real code stays in
 * process variables and events.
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
            Map.entry("NEW_PAYEE_CAP_EXCEEDED", "This payment is over the limit for a new payee. No money moved. Lower the amount, or try again later."),
            Map.entry("STEP_UP_EXPIRED", "The confirmation timed out. No money moved. Start the payment again."),
            Map.entry("STEP_UP_ATTEMPTS_EXCEEDED", "Too many wrong confirmations. No money moved. Start the payment again."),
            Map.entry("CREDITOR_ACCOUNT_CLOSED", "The payment could not reach that account. No money moved. Check the details with the person you are paying."),
            Map.entry("CREDITOR_ACCOUNT_INVALID", "The receiving account details are not valid. No money moved. Check the account number and try again."));

    /** Shown for any code without fixed wording. Never names the cause. */
    public static final String GENERIC = "The payment could not be completed. No money moved. Please contact us if you need help.";

    /** The one neutral code the customer channel sees for any refusal code that has no fixed wording. */
    public static final String DECLINED = "PAYMENT_DECLINED";

    /** Codes the BFF raises itself, with its own text; they pass the create-payment refusal unchanged. */
    private static final Set<String> BFF_OWNED = Set.of("STEP_UP_RATE_LIMITED", "STEP_UP_UNAVAILABLE", "PAYMENT_TYPE_UNSUPPORTED");

    /** Codes the create-payment contract lists, each with the BFF's own fixed text: the code is kept, the upstream text never is. */
    private static final Map<String, String> CONTRACT = Map.of(
            "ACCOUNT_NOT_OWNED", "That account is not one of yours. Check the account and try again.",
            "IDEMPOTENCY_KEY_REUSE_MISMATCH", "This request key was already used for a different payment. Start the payment again.",
            "IDEMPOTENCY_IN_FLIGHT", "This payment is still being processed. Wait a moment before you try again.",
            "SERVICE_UNAVAILABLE", "Payments are not available right now. Nothing was sent; try again shortly.");

    private RefusalWording() {
    }

    /** The customer message for a refusal code: fixed wording, else the generic text. Never the raw code or upstream text. */
    public static String forCustomer(String reasonCode) {
        return of(reasonCode).orElse(GENERIC);
    }

    /** The code the customer channel may see: the code itself only if it has fixed wording, else {@link #DECLINED}. */
    public static String publicCode(String reasonCode) {
        if (reasonCode == null) {
            return null;
        }
        return WORDS.containsKey(reasonCode) ? reasonCode : DECLINED;
    }

    /** The fixed text of a contract-listed create-payment code that is not a status reason. */
    public static Optional<String> contractWording(String code) {
        return Optional.ofNullable(code == null ? null : CONTRACT.get(code));
    }

    /** True for a code the BFF raises itself with its own text. */
    public static boolean isBffOwned(String code) {
        return code != null && BFF_OWNED.contains(code);
    }

    public static Optional<String> of(String reasonCode) {
        return Optional.ofNullable(reasonCode == null ? null : WORDS.get(reasonCode));
    }
}
