package com.horus.bap.paymenthubacl.domain.model;

/**
 * The class of a hub status for reconciliation, which ties like to like: settled value to the hub's settlement statement and the
 * settlement GL, in-flight items to the open queue, rejections and returns to their own lines. A mix of the four never agrees to
 * anything a bank holds (D-127).
 */
public enum StatusClass {
    /** {@code ACSC}: settled. */
    SETTLED,
    /** {@code ACTC}, {@code ACCP}, {@code PDNG}, {@code ACSP}: not yet settled. */
    IN_FLIGHT,
    /** {@code RJCT}. */
    REJECTED,
    /** {@code RETURNED}: settled once, then sent back. */
    RETURNED;

    public static StatusClass of(HubStatus status) {
        return switch (status) {
            case ACSC -> SETTLED;
            case RJCT -> REJECTED;
            case RETURNED -> RETURNED;
            case ACTC, ACCP, PDNG, ACSP, NOT_FOUND -> IN_FLIGHT;
        };
    }
}
