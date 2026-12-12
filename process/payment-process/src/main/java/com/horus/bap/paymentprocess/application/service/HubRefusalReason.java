package com.horus.bap.paymentprocess.application.service;

/**
 * The reason a hub refusal carries into the case. The canonical code that payment-hub-acl derived from the ISO code (for example
 * BE01 becomes NAME_MISMATCH) wins, so the edge shows the fixed wording for it (#451). The ISO code is the fallback only when the
 * canonical one is missing or generic.
 */
final class HubRefusalReason {

    private static final String GENERIC = "HUB_REJECTED";
    private static final String UNMAPPED = "UNMAPPED";

    private HubRefusalReason() {
    }

    static String of(String reasonCode, String isoReasonCode) {
        boolean specific = reasonCode != null && !reasonCode.isBlank() && !GENERIC.equals(reasonCode) && !UNMAPPED.equals(reasonCode);
        if (specific) {
            return reasonCode;
        }
        if (isoReasonCode != null && !isoReasonCode.isBlank()) {
            return isoReasonCode;
        }
        return reasonCode == null ? "" : reasonCode;
    }
}
