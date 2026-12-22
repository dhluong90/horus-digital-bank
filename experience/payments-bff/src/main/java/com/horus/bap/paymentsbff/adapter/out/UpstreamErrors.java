package com.horus.bap.paymentsbff.adapter.out;

import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Unavailable;
import java.util.Map;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/**
 * Turns an upstream failure into a BFF error. Only codes on the list below get through, each with a fixed plain message, so no upstream
 * wording and nothing the customer typed is echoed. Any other 4xx, and any 5xx or timeout, is "payments are not available".
 */
public final class UpstreamErrors {

    private record Known(int status, String bffCode, String message) {
    }

    private static final Map<String, Known> KNOWN = Map.ofEntries(
            Map.entry("VALIDATION_FAILED", new Known(422, "VALIDATION_FAILED", "Check the details and try again.")),
            Map.entry("PAYMENT_METHOD_UNKNOWN", new Known(422, "PAYMENT_METHOD_UNKNOWN", "This way of paying is not available.")),
            Map.entry("QR_PAYLOAD_INVALID", new Known(422, "QR_PAYLOAD_INVALID", "This QR cannot be read.")),
            Map.entry("QR_PROXY_TYPE_UNSUPPORTED", new Known(422, "QR_PROXY_TYPE_UNSUPPORTED", "This QR type is not supported. Pay another way.")),
            Map.entry("PROXY_NOT_FOUND", new Known(422, "PROXY_NOT_FOUND", "This is not registered with PayNow. Check the number.")),
            Map.entry("PROXY_LOOKUP_RATE_LIMITED", new Known(429, "RATE_LIMITED", "Too many name checks. Wait a few minutes, then try again.")),
            Map.entry("HUB_TIMEOUT", new Known(504, "NAME_CHECK_TIMEOUT", "We could not check the name in time. Nothing was sent. Try again in a moment.")),
            Map.entry("HUB_UNAVAILABLE", new Known(503, "NAME_CHECK_UNAVAILABLE", "We could not check the name right now. Nothing was sent. Try again in a moment.")),
            Map.entry("ACCOUNT_NAME_UNAVAILABLE", new Known(422, "ACCOUNT_NAME_UNAVAILABLE", "We cannot show a name for this account. Check the number.")),
            Map.entry("PROXY_LOOKUP_NOT_FOUND", new Known(404, "PROXY_LOOKUP_NOT_FOUND", "There is no name check like this. Check the name again.")),
            Map.entry("PROXY_LOOKUP_ALREADY_CONFIRMED", new Known(409, "PROXY_LOOKUP_ALREADY_CONFIRMED", "This name check was already used. Check the name again.")),
            Map.entry("PROXY_LOOKUP_EXPIRED", new Known(409, "PROXY_LOOKUP_EXPIRED", "The name check timed out. Nothing was sent. Check the name again.")),
            Map.entry("PROXY_LOOKUP_MISMATCH", new Known(422, "PROXY_LOOKUP_MISMATCH", "The name no longer matches. Nothing was sent. Check the name again.")),
            Map.entry("QR_AMOUNT_MISMATCH", new Known(422, "QR_AMOUNT_MISMATCH", RefusalWording.of("QR_AMOUNT_MISMATCH").orElseThrow())),
            Map.entry("QR_REFERENCE_MISMATCH", new Known(422, "QR_REFERENCE_MISMATCH", RefusalWording.of("QR_REFERENCE_MISMATCH").orElseThrow())),
            Map.entry("QR_EXPIRED", new Known(422, "QR_EXPIRED", RefusalWording.of("QR_EXPIRED").orElseThrow())),
            Map.entry("NAME_CHECK_REQUIRED", new Known(422, "NAME_CHECK_REQUIRED", RefusalWording.of("NAME_CHECK_REQUIRED").orElseThrow())),
            Map.entry("PAYEE_NOT_FOUND", new Known(404, "PAYEE_NOT_FOUND", "There is no such payee in your list.")),
            Map.entry("PROXY_REGISTRATION_NOT_FOUND", new Known(404, "PROXY_REGISTRATION_NOT_FOUND", "There is no PayNow proxy like this for you.")),
            Map.entry("ACCOUNT_NOT_FOUND", new Known(404, "ACCOUNT_NOT_FOUND", "There is no such account for you.")),
            Map.entry("ACCOUNT_NOT_ACTIVE", new Known(422, "ACCOUNT_NOT_ACTIVE", "PayNow can only be linked to an open account.")),
            Map.entry("PROXY_NOT_OWNED", new Known(422, "PROXY_NOT_OWNED", "This mobile number or NRIC is not the one the bank holds for you.")),
            Map.entry("PROXY_TYPE_NOT_SUPPORTED", new Known(422, "PROXY_TYPE_NOT_SUPPORTED", "Only a mobile number or NRIC can be linked.")),
            Map.entry("PROXY_ALREADY_REGISTERED", new Known(409, "PROXY_ALREADY_REGISTERED", "This is already linked to a PayNow account at this bank. Remove it first to link it again.")),
            Map.entry("PROXY_REGISTERED_AT_OTHER_BANK", new Known(409, "PROXY_REGISTERED_AT_OTHER_BANK", "This is linked to PayNow at another bank. Remove it there first, then link it here.")),
            Map.entry("PROXY_REGISTRATION_REFUSED", new Known(422, "PROXY_REGISTRATION_REFUSED", "PayNow did not accept this registration.")),
            Map.entry("MANDATE_NOT_FOUND", new Known(404, "MANDATE_NOT_FOUND", "There is no direct debit like this for you.")),
            Map.entry("MANDATE_STATE_CONFLICT", new Known(409, "MANDATE_STATE_CONFLICT", "This direct debit has changed. Open your direct debits to see where it stands.")),
            Map.entry("MANDATE_REQUEST_EXPIRED", new Known(422, "MANDATE_REQUEST_EXPIRED", "This request ran out of time. Ask the organisation to send it again.")),
            Map.entry("MANDATE_LIMIT_EXCEEDS_REQUEST", new Known(422, "MANDATE_LIMIT_EXCEEDS_REQUEST", "That is more than the organisation asked for. Choose a lower limit.")),
            Map.entry("MANDATE_REFUSED", new Known(422, "MANDATE_REFUSED", "The bank did not accept this change. Nothing was changed.")),
            Map.entry("STEP_UP_REQUIRED", new Known(422, "STEP_UP_REQUIRED", "Confirm it's you first.")),
            Map.entry("STEP_UP_INVALID", new Known(422, "STEP_UP_INVALID", "That confirmation does not match this change. Confirm it's you again.")),
            Map.entry("PAYEE_EXISTS", new Known(409, "PAYEE_EXISTS", "This payee is already in your list.")),
            Map.entry("PAYEE_LIMIT_REACHED", new Known(409, "PAYEE_LIMIT_REACHED", "Your payee list is full. Delete one first.")),
            Map.entry("FEATURE_NOT_ENABLED", new Known(404, "FEATURE_NOT_ENABLED", RefusalWording.contractWording("FEATURE_NOT_ENABLED").orElseThrow())),
            Map.entry("MONEY_LOCK_ALREADY_ON", new Known(409, "MONEY_LOCK_ALREADY_ON", RefusalWording.contractWording("MONEY_LOCK_ALREADY_ON").orElseThrow())),
            Map.entry("MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE", new Known(422, "MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE",
                    RefusalWording.contractWording("MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE").orElseThrow())),
            Map.entry("MONEY_LOCK_NOT_FOUND", new Known(404, "MONEY_LOCK_NOT_FOUND", RefusalWording.contractWording("MONEY_LOCK_NOT_FOUND").orElseThrow())),
            Map.entry("MONEY_LOCK_STATE_CONFLICT", new Known(409, "MONEY_LOCK_STATE_CONFLICT", RefusalWording.contractWording("MONEY_LOCK_STATE_CONFLICT").orElseThrow())),
            Map.entry("LIMIT_ABOVE_BANK_MAXIMUM", new Known(422, "LIMIT_ABOVE_BANK_MAXIMUM", RefusalWording.contractWording("LIMIT_ABOVE_BANK_MAXIMUM").orElseThrow())),
            Map.entry("LIMIT_TYPE_UNKNOWN", new Known(404, "LIMIT_TYPE_UNKNOWN", RefusalWording.contractWording("LIMIT_TYPE_UNKNOWN").orElseThrow())),
            Map.entry("LIMIT_CHANGED", new Known(409, "LIMIT_CHANGED", RefusalWording.contractWording("LIMIT_CHANGED").orElseThrow())),
            Map.entry("LIMIT_NO_RAISE_WAITING", new Known(409, "LIMIT_NO_RAISE_WAITING", RefusalWording.contractWording("LIMIT_NO_RAISE_WAITING").orElseThrow())),
            Map.entry("CORRIDOR_CAP_EXCEEDED", new Known(422, "CORRIDOR_CAP_EXCEEDED", RefusalWording.of("CORRIDOR_CAP_EXCEEDED").orElseThrow())),
            Map.entry("CORRIDOR_NOT_AVAILABLE", new Known(422, "CORRIDOR_NOT_AVAILABLE", RefusalWording.of("CORRIDOR_NOT_AVAILABLE").orElseThrow())),
            Map.entry("FX_PAIR_NOT_SUPPORTED", new Known(422, "FX_PAIR_NOT_SUPPORTED", RefusalWording.of("FX_PAIR_NOT_SUPPORTED").orElseThrow())),
            Map.entry("FX_QUOTE_EXPIRED", new Known(422, "FX_QUOTE_EXPIRED", RefusalWording.of("FX_QUOTE_EXPIRED").orElseThrow())),
            Map.entry("FX_QUOTE_USED", new Known(422, "FX_QUOTE_USED", RefusalWording.of("FX_QUOTE_USED").orElseThrow())),
            Map.entry("FX_QUOTE_MISMATCH", new Known(422, "FX_QUOTE_MISMATCH", RefusalWording.of("FX_QUOTE_MISMATCH").orElseThrow())),
            Map.entry("FX_QUOTE_UNKNOWN", new Known(422, "FX_QUOTE_UNKNOWN", RefusalWording.of("FX_QUOTE_UNKNOWN").orElseThrow())),
            Map.entry("FX_QUOTE_REQUIRED", new Known(422, "FX_QUOTE_REQUIRED", RefusalWording.of("FX_QUOTE_REQUIRED").orElseThrow())),
            Map.entry("PURPOSE_REQUIRED", new Known(422, "PURPOSE_REQUIRED", RefusalWording.of("PURPOSE_REQUIRED").orElseThrow())),
            Map.entry("BENEFICIARY_INCOMPLETE", new Known(422, "BENEFICIARY_INCOMPLETE", RefusalWording.of("BENEFICIARY_INCOMPLETE").orElseThrow())),
            Map.entry("FX_QUOTE_RATE_LIMITED", new Known(429, "FX_QUOTE_RATE_LIMITED", RefusalWording.of("FX_QUOTE_RATE_LIMITED").orElseThrow())),
            Map.entry("RECALL_NOT_ALLOWED", new Known(422, "RECALL_NOT_ALLOWED", "This payment cannot be recalled. Contact us if you need help.")),
            Map.entry("RECALL_WINDOW_PASSED", new Known(422, "RECALL_WINDOW_PASSED", "It is too late to ask for this payment back here. Contact us.")),
            Map.entry("RECALL_ALREADY_OPEN", new Known(409, "RECALL_ALREADY_OPEN", "You already asked for this payment back. We will tell you the answer.")),
            Map.entry("RECALL_NOT_FOUND", new Known(404, "RECALL_NOT_FOUND", "There is no request to get this payment back.")),
            Map.entry("PAYMENT_NOT_FOUND", new Known(404, "PAYMENT_NOT_FOUND", "There is no such payment for you.")),
            Map.entry("ENTRY_NOT_FOUND", new Known(404, "ENTRY_NOT_FOUND", "There is no such entry on this account.")),
            Map.entry("CORE_UNAVAILABLE", new Known(503, "ACTIVITY_UNAVAILABLE", "We cannot show your account activity right now. Try again shortly.")),
            Map.entry("BILLER_NOT_FOUND", new Known(404, "BILLER_NOT_FOUND", "This biller is not available. Choose another.")),
            Map.entry("BILLER_REFERENCE_INVALID", new Known(422, "BILLER_REFERENCE_INVALID", "Check the reference and try again.")),
            Map.entry("BILLER_LOOKUPS_LIMITED", new Known(429, "RATE_LIMITED", "Too many checks in a short time. Wait a minute, then try again.")),
            Map.entry("BILLER_DIRECTORY_UNAVAILABLE", new Known(503, "BILLER_DIRECTORY_UNAVAILABLE", "We could not load the billers right now. Try again in a moment.")),
            Map.entry("STANDING_INSTRUCTION_NOT_FOUND", new Known(404, "STANDING_INSTRUCTION_NOT_FOUND", "There is no such repeating payment for you.")),
            Map.entry("STANDING_INSTRUCTION_STATE_CONFLICT", new Known(409, "STANDING_INSTRUCTION_STATE_CONFLICT", "This repeating payment has already ended.")),
            Map.entry("PAYMENT_STATE_CONFLICT", new Known(409, "PAYMENT_NOT_SCHEDULED", "This payment is no longer waiting for its day, so it cannot be cancelled.")),
            Map.entry("IDEMPOTENCY_KEY_REUSE_MISMATCH", new Known(422, "IDEMPOTENCY_KEY_REUSE_MISMATCH", "This key was already used for a different request.")),
            Map.entry("IDEMPOTENCY_IN_FLIGHT", new Known(409, "IDEMPOTENCY_IN_FLIGHT", "The first request with this key is still running. Try again in a second.")));

    private static final int DEFAULT_RETRY_AFTER_SECONDS = 60;

    private UpstreamErrors() {
    }

    public static RuntimeException of(RestClientResponseException e, ObjectMapper json) {
        String code = null;
        try {
            Map<?, ?> problem = json.readValue(e.getResponseBodyAsByteArray(), Map.class);
            code = problem.get("code") == null ? null : String.valueOf(problem.get("code"));
        } catch (RuntimeException ignored) {
            // an unreadable body is treated as an unknown code
        }
        Known k = code == null ? null : KNOWN.get(code);
        // A 5xx is "payments are not available" unless it is a named, safe-to-show failure of the name check.
        if (e.getStatusCode().is5xxServerError() && (k == null || k.status() != e.getStatusCode().value())) {
            return new Unavailable("upstream answered " + e.getStatusCode().value(), e);
        }
        if (k == null) {
            return new Unavailable("upstream refused with " + e.getStatusCode().value(), e);
        }
        Integer retryAfter = null;
        if (k.status() == 503 || k.status() == 504) {
            String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
            retryAfter = header == null ? null : parse(header, 1);
        } else if (k.status() == 429 || "IDEMPOTENCY_IN_FLIGHT".equals(code)) {
            retryAfter = parse(e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After"), "IDEMPOTENCY_IN_FLIGHT".equals(code) ? 1 : DEFAULT_RETRY_AFTER_SECONDS);
        }
        return new Refused(k.status(), k.bffCode(), k.message(), retryAfter);
    }

    public static RuntimeException unreachable(ResourceAccessException e) {
        return new Unavailable("upstream unreachable", e);
    }

    private static int parse(String v, int fallback) {
        try {
            return v == null ? fallback : Math.max(1, Integer.parseInt(v.trim()));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
