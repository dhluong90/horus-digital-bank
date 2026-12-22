package com.horus.bap.payments.domain.model.ops;

import com.horus.bap.payments.domain.model.v2.HubStatus;

/**
 * The status classes of the hub's daily order report: SETTLED ties to the hub's settlement statement, IN_FLIGHT to the open queue,
 * REJECTED and RETURNED to their own lines. UNKNOWN is ours alone: we do not know what became of the order.
 */
public enum StatusClass {
    SETTLED, IN_FLIGHT, REJECTED, RETURNED, UNKNOWN;

    public static StatusClass ofHub(HubStatus s) {
        return switch (s) {
            case ACSC -> SETTLED;
            case ACTC, ACCP, PDNG, ACSP -> IN_FLIGHT;
            case RJCT -> REJECTED;
            case RETURNED -> RETURNED;
            case NOT_FOUND -> UNKNOWN;
        };
    }

    /** Our order status (a v2 state name) read as a class. */
    public static StatusClass ofOurs(String status) {
        return switch (status) {
            case "SETTLED", "COMPLETED" -> SETTLED;
            case "FAILED", "REJECTED", "EXPIRED" -> REJECTED;
            case "RETURNED" -> RETURNED;
            case "UNKNOWN" -> UNKNOWN;
            default -> IN_FLIGHT; // AUTHORISED, ROUTED and SENT: handed to the hub and not finished
        };
    }
}
