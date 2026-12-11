package com.horus.bap.paymentsbff.domain.model;

import java.util.Map;
import java.util.Optional;

/**
 * The fixed words for the reasons a PayNow or QR payment is refused (#437). The upstream text is never shown: it could carry what the
 * customer scanned or typed. A code not on this list keeps the wording of the process.
 */
public final class RefusalWording {

    private static final Map<String, String> WORDS = Map.of(
            "QR_AMOUNT_MISMATCH", "This QR fixes the amount. Pay the amount shown.",
            "QR_REFERENCE_MISMATCH", "This QR fixes the reference. Pay with the reference shown.",
            "QR_EXPIRED", "This QR has expired. Ask for a new one.",
            "QR_PAYLOAD_INVALID", "This QR cannot be read.",
            "QR_PROXY_TYPE_UNSUPPORTED", "This QR type is not supported. Pay another way.",
            "PROXY_LOOKUP_MISMATCH", "The name no longer matches. Nothing was sent. Check the name again.",
            "PROXY_LOOKUP_EXPIRED", "The name check timed out. Nothing was sent. Check the name again.",
            "NAME_CHECK_REQUIRED", "Check the name before you pay.",
            "NAME_MISMATCH", "The name does not match the account. No money moved. Check the name and try again.");

    private RefusalWording() {
    }

    public static Optional<String> of(String reasonCode) {
        return Optional.ofNullable(reasonCode == null ? null : WORDS.get(reasonCode));
    }
}
