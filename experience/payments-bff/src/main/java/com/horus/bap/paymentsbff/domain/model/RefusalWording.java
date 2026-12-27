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
            Map.entry("PROXY_KIND_NOT_ALLOWED", "This kind of payment does not take that PayNow payee. Nothing was sent. Choose another way to pay."),
            Map.entry("NAME_MISMATCH", "The name does not match the account. No money moved. Check the name and try again."),
            Map.entry("LIMIT_EXCEEDED", "This payment is over your limit. No money moved. Lower the amount or change your limit in Settings."),
            Map.entry("PER_PAYMENT_LIMIT_EXCEEDED", "This payment is over the per-payment limit for this type of payment. No money moved. Lower the amount."),
            Map.entry("INSUFFICIENT_FUNDS", "There is not enough money in the account. No money moved. Lower the amount or add funds."),
            Map.entry("FUNDS_LOCKED", "This payment needs money you have locked. No money moved. Lower the amount or unlock the money first."),
            Map.entry("NEW_PAYEE_CAP_EXCEEDED", "This payment is over the limit for a new payee. No money moved. Lower the amount, or try again later."),
            Map.entry("COOLING_OFF_ACTIVE", "Nothing was sent. Payments open again at the time shown."),
            Map.entry("SCHEDULE_CANCELLED", "You cancelled this scheduled payment. No money moved."),
            Map.entry("HOLD_CANCELLED", "This payment was cancelled. No money moved. Contact us if you need help."),
            Map.entry("PAYMENT_TYPE_SUSPENDED", "This payment type is not available right now. Nothing was sent. Try another way to pay."),
            Map.entry("DIGITAL_PAYMENTS_FROZEN", "Payments are switched off on this account. Nothing was sent. Contact us to switch them on."),
            Map.entry("PAYMENT_BLOCKED", "This payment cannot be made right now. Nothing was sent. Contact us if you need help."),
            Map.entry("DUPLICATE_DECLINED", "You chose not to send it again. Nothing was sent and no money moved."),
            Map.entry("DUPLICATE_NOT_CONFIRMED", "We did not hear from you, so the payment was not sent. No money moved. Start it again if you still want it."),
            Map.entry("STEP_UP_EXPIRED", "The confirmation timed out. No money moved. Start the payment again."),
            Map.entry("STEP_UP_ATTEMPTS_EXCEEDED", "Too many wrong confirmations. No money moved. Start the payment again."),
            Map.entry("CREDITOR_ACCOUNT_CLOSED", "The payment could not reach that account. No money moved. Check the details with the person you are paying."),
            Map.entry("CREDITOR_ACCOUNT_INVALID", "The receiving account details are not valid. No money moved. Check the account number and try again."),
            Map.entry("LIMIT_ABOVE_BANK_MAXIMUM", "That is more than the bank allows. Nothing was changed. Choose a lower limit."),
            Map.entry("LIMIT_TYPE_UNKNOWN", "There is no limit for this type of payment."),
            Map.entry("LIMIT_CHANGED", "Your limit changed. Open Limits to see where it stands."),
            Map.entry("LIMIT_NO_RAISE_WAITING", "There is no higher limit waiting to start."),
            Map.entry("CORRIDOR_CAP_EXCEEDED", "This is more than you can send to that country in one payment. Nothing was sent. Lower the amount."),
            Map.entry("CORRIDOR_NOT_AVAILABLE", "We cannot send to that country this way. Nothing was sent. Try another way to pay."),
            Map.entry("FX_PAIR_NOT_SUPPORTED", "We cannot send that currency from this account. Nothing was sent. Try another currency."),
            Map.entry("FX_QUOTE_RATE_LIMITED", "Too many rate requests. Wait a moment, then ask again."),
            Map.entry("FX_QUOTE_EXPIRED", "The rate has run out. Nothing was sent. Get a new rate and confirm again."),
            Map.entry("FX_QUOTE_USED", "This rate was already used. Nothing was sent. Get a new rate."),
            Map.entry("FX_QUOTE_MISMATCH", "The payment no longer matches the rate you saw. Nothing was sent. Get a new rate."),
            Map.entry("FX_QUOTE_UNKNOWN", "We do not have that rate any more. Nothing was sent. Get a new rate."),
            Map.entry("FX_QUOTE_REQUIRED", "Get a rate before you pay. Nothing was sent."),
            Map.entry("PURPOSE_REQUIRED", "Choose the reason for this payment. Nothing was sent."),
            Map.entry("BILLER_REFERENCE_INVALID", "Check the reference and try again. Nothing was sent."),
            Map.entry("PURPOSE_NOT_ALLOWED", "That reason is not offered for this payment. Nothing was sent. Choose again."),
            Map.entry("CHARGE_BEARER_NOT_OFFERED", "That way of paying the charges is not offered for this rate. Nothing was sent. Choose again."),
            Map.entry("CREDITOR_KIND_NOT_ALLOWED", "This payment cannot be sent to that kind of beneficiary. Nothing was sent. Try another way to pay."),
            Map.entry("FX_QUOTE_NOT_APPLICABLE", "A rate is not needed for this payment. Nothing was sent."),
            Map.entry("BENEFICIARY_INCOMPLETE", "Some details of the person you are paying are missing. Nothing was sent."));

    /**
     * Codes of a screening outcome. The customer is told only that the payment cannot be made and to contact the bank: never that a screen
     * ran, which party or list, or what it found. They keep the code {@link #DECLINED}, so the word "screening" never reaches the app.
     */
    private static final Set<String> SCREENING = Set.of("NOT_SCREENED", "SCREENING_UNAVAILABLE", "SCREENING_NAME_UNAVAILABLE", "SCREENING_REVIEW_REQUIRED", "SANCTIONS_HIT");

    /** Shown for any code without fixed wording. Never names the cause. */
    public static final String GENERIC = "The payment could not be completed. No money moved. Please contact us if you need help.";

    /** The one neutral code the customer channel sees for any refusal code that has no fixed wording. */
    public static final String DECLINED = "PAYMENT_DECLINED";

    /** Codes the BFF raises itself, with its own text; they pass the create-payment refusal unchanged. */
    private static final Set<String> BFF_OWNED = Set.of("STEP_UP_RATE_LIMITED", "STEP_UP_UNAVAILABLE", "PAYMENT_TYPE_UNSUPPORTED", "CHANNEL_NOT_ALLOWED");

    /** Codes the create-payment contract lists, each with the BFF's own fixed text: the code is kept, the upstream text never is. */
    private static final Map<String, String> CONTRACT = Map.ofEntries(
            Map.entry("ACCOUNT_NOT_OWNED", "That account is not one of yours. Check the account and try again."),
            Map.entry("IDEMPOTENCY_KEY_REUSE_MISMATCH", "This request key was already used for a different payment. Start the payment again."),
            Map.entry("PAYMENT_NOT_FOUND", "There is no such payment for you."),
            Map.entry("CASE_CHANGED", "This payment changed since you looked at it. Open it again to check the details."),
            Map.entry("PAYMENT_NOT_WAITING", "This payment is not waiting for your answer. It may already be answered or ended. Open it to see where it stands."),
            Map.entry("IDEMPOTENCY_IN_FLIGHT", "This payment is still being processed. Wait a moment before you try again."),
            Map.entry("SERVICE_UNAVAILABLE", "Payments are not available right now. Nothing was sent; try again shortly."),
            Map.entry("FEATURE_NOT_ENABLED", "Money Lock is not available for you."),
            Map.entry("MONEY_LOCK_ALREADY_ON", "Money Lock is already on for this account."),
            Map.entry("MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE", "That is more than you have available. Nothing was locked. Choose a smaller amount."),
            Map.entry("MONEY_LOCK_NOT_FOUND", "There is no such Money Lock for you."),
            Map.entry("MONEY_LOCK_STATE_CONFLICT", "This Money Lock has changed. Open Money Lock to see where it stands."),
            Map.entry("LIMIT_ABOVE_BANK_MAXIMUM", "That is more than the bank allows. Nothing was changed. Choose a lower limit."),
            Map.entry("LIMIT_TYPE_UNKNOWN", "There is no limit for this type of payment."),
            Map.entry("LIMIT_CHANGED", "Your limit changed. Open Limits to see where it stands."),
            Map.entry("LIMIT_NO_RAISE_WAITING", "There is no higher limit waiting to start."));

    /** Every other error code the channel contract lists. The BFF raises these itself or maps them from upstream with its own text. */
    private static final Set<String> CHANNEL = Set.of(
            "ACCOUNT_NAME_UNAVAILABLE", "ACCOUNT_NOT_ACTIVE", "ACCOUNT_NOT_FOUND", "NAME_CHECK_TIMEOUT", "NAME_CHECK_UNAVAILABLE",
            "PAYEE_EXISTS", "PAYEE_LIMIT_REACHED", "PAYEE_NOT_FOUND", "PAYMENT_METHOD_UNKNOWN", "PAYMENT_NOT_PENDING",
            "PROXY_ALREADY_REGISTERED", "PROXY_LOOKUP_ALREADY_CONFIRMED", "PROXY_LOOKUP_NOT_FOUND", "PROXY_NOT_FOUND", "PROXY_NOT_OWNED",
            "PROXY_REGISTERED_AT_OTHER_BANK", "PROXY_REGISTRATION_NOT_FOUND", "PROXY_REGISTRATION_REFUSED", "PROXY_TYPE_NOT_SUPPORTED",
            "RATE_LIMITED", "SAME_ACCOUNT", "STEP_UP_ACTION_UNSUPPORTED", "STEP_UP_ALREADY_VERIFIED", "STEP_UP_CUSTOMER_LOCKED",
            "STEP_UP_INVALID", "STEP_UP_LOCKED", "STEP_UP_METHOD_UNSUPPORTED", "STEP_UP_NOT_FOUND", "STEP_UP_PROOF_INVALID",
            "STEP_UP_REQUIRED", "VALIDATION_FAILED", "PAYMENT_DECLINED",
            "MANDATE_NOT_FOUND", "MANDATE_STATE_CONFLICT", "MANDATE_REQUEST_EXPIRED", "MANDATE_LIMIT_EXCEEDS_REQUEST", "MANDATE_REFUSED",
            "MANDATE_RESULT_UNKNOWN", "MANDATE_UNAVAILABLE",
            // Mapped from upstream by UpstreamErrors with the BFF's own text; without them the customer saw PAYMENT_DECLINED (#317).
            "BILLER_DIRECTORY_UNAVAILABLE", "BILLER_NOT_FOUND", "BILLER_REFERENCE_INVALID", "PAYMENT_NOT_SCHEDULED",
            "STANDING_INSTRUCTION_NOT_FOUND", "STANDING_INSTRUCTION_STATE_CONFLICT", "RECALL_ALREADY_OPEN", "RECALL_NOT_ALLOWED",
            "RECALL_NOT_FOUND", "RECALL_WINDOW_PASSED", "ENTRY_NOT_FOUND", "ACTIVITY_UNAVAILABLE");

    private RefusalWording() {
    }

    /** The customer message for a refusal code: fixed wording, else the generic text. Never the raw code or upstream text. */
    public static String forCustomer(String reasonCode) {
        if (reasonCode != null && SCREENING.contains(reasonCode)) {
            return WORDS.get("PAYMENT_BLOCKED");
        }
        return of(reasonCode).orElse(GENERIC);
    }

    /**
     * The customer message for a refusal. A limit refusal that comes with the figures the process recorded names the limit that refused:
     * the daily one with what is left today, or the one for a single payment, which says nothing about today (#628). The figures are the
     * lowest of every limit that applied, never a literal here. Any other code, or a limit refusal without figures, gets the fixed wording
     * of {@link #forCustomer(String)}.
     */
    public static String forCustomer(String reasonCode, PaymentStatus.LimitDetail limit) {
        if ("PER_PAYMENT_LIMIT_EXCEEDED".equals(reasonCode) && limit != null && limit.perPayment() != null) {
            String over = "This payment is over your limit of " + show(limit.perPayment()) + " for one payment of this type. No money moved.";
            return limit.perPayment().minorUnits() > 0 ? over + " Send " + show(limit.perPayment()) + " or less." : over + " Contact us if you need help.";
        }
        if (!"LIMIT_EXCEEDED".equals(reasonCode) || limit == null || limit.daily() == null || limit.remaining() == null) {
            return forCustomer(reasonCode);
        }
        return "This payment is over your daily limit of " + show(limit.daily()) + " for this type of payment. You have "
                + show(limit.remaining()) + " left today. No money moved.";
    }

    private static String show(com.horus.bap.commons.money.Money m) {
        java.text.NumberFormat f = java.text.NumberFormat.getNumberInstance(java.util.Locale.ENGLISH);
        int digits = m.currency().getDefaultFractionDigits();
        f.setMinimumFractionDigits(digits);
        f.setMaximumFractionDigits(digits);
        return m.currency().getCurrencyCode() + " " + f.format(java.math.BigDecimal.valueOf(m.minorUnits(), digits));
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

    /** True if the channel may show this code: a wording key, a contract code or a code the BFF raises itself. */
    public static boolean isChannelCode(String code) {
        return code != null && (WORDS.containsKey(code) || CONTRACT.containsKey(code) || BFF_OWNED.contains(code) || CHANNEL.contains(code));
    }

    /** The code any error body may carry: itself if the BFF owns it, else {@link #DECLINED}. */
    public static String channelCode(String code) {
        return isChannelCode(code) ? code : DECLINED;
    }

    /** Fixed wording for a code, if the BFF has any. */
    public static Optional<String> wordingFor(String code) {
        return of(code).or(() -> contractWording(code));
    }
}
