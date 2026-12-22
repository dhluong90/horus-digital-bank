package com.horus.bap.paymentprocess.domain.model;

import java.util.Map;
import java.util.Optional;

/**
 * The refusals payments gives when it creates an overseas order (M6, #333 to #335) and the words the customer reads for each. They refuse
 * the order itself, so nothing exists in payments and the process ends the case REJECTED with the code. The wording never names the
 * cause beyond what the customer must do next, and never echoes what was typed. The codes are payments' own (its openapi lists them); the
 * words match the payments BFF's, so a case read and the app say the same thing.
 */
public final class OverseasRefusals {

    private static final Map<String, String> WORDS = Map.ofEntries(
            Map.entry("CREDITOR_KIND_NOT_ALLOWED", "This payment cannot be sent to that kind of beneficiary. Nothing was sent. Try another way to pay."),
            Map.entry("FX_QUOTE_REQUIRED", "Get a rate before you pay. Nothing was sent."),
            Map.entry("FX_QUOTE_UNKNOWN", "We do not have that rate any more. Nothing was sent. Get a new rate."),
            Map.entry("FX_QUOTE_USED", "This rate was already used. Nothing was sent. Get a new rate."),
            Map.entry("FX_QUOTE_EXPIRED", "The rate has run out. Nothing was sent. Get a new rate and confirm again."),
            Map.entry("FX_QUOTE_MISMATCH", "The payment no longer matches the rate you saw. Nothing was sent. Get a new rate."),
            Map.entry("FX_QUOTE_NOT_APPLICABLE", "A rate is not needed for this payment. Nothing was sent."),
            Map.entry("FX_PAIR_NOT_SUPPORTED", "We cannot send that currency from this account. Nothing was sent. Try another currency."),
            Map.entry("CORRIDOR_NOT_AVAILABLE", "We cannot send to that country this way. Nothing was sent. Try another way to pay."),
            Map.entry("CORRIDOR_CAP_EXCEEDED", "This is more than you can send to that country in one payment. Nothing was sent. Lower the amount."),
            Map.entry("CHARGE_BEARER_NOT_OFFERED", "That way of paying the charges is not offered for this rate. Nothing was sent. Choose again."),
            Map.entry("PURPOSE_REQUIRED", "Choose the reason for this payment. Nothing was sent."),
            Map.entry("PURPOSE_NOT_ALLOWED", "That reason is not offered for this payment. Nothing was sent. Choose again."),
            Map.entry("BENEFICIARY_INCOMPLETE", "Some details of the person you are paying are missing. Nothing was sent."));

    private OverseasRefusals() {
    }

    /** True for a code that refuses an overseas order at creation: every FX_QUOTE_ code and the codes listed here. */
    public static boolean refuses(String code) {
        return code != null && (code.startsWith("FX_QUOTE_") || WORDS.containsKey(code));
    }

    /** What the customer reads; a code without fixed wording gets none (the caller shows its generic text). */
    public static Optional<String> wording(String code) {
        return Optional.ofNullable(WORDS.get(code));
    }
}
