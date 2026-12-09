package com.horus.bap.payments.domain.model.v2;

/**
 * A status the payment hub reports, with the ranking of ADR-0008: ACTC &lt; ACCP = PDNG &lt; ACSP &lt; ACSC. RJCT is final
 * before settlement; RETURNED follows ACSC; NOT_FOUND is a query answer only.
 */
public enum HubStatus {
    NOT_FOUND(0),
    ACTC(1),
    ACCP(2),
    PDNG(2),
    ACSP(3),
    ACSC(4),
    RJCT(5),
    RETURNED(6);

    private final int rank;

    HubStatus(int rank) {
        this.rank = rank;
    }

    public int rank() {
        return rank;
    }

    /** The hub has the order (anything but NOT_FOUND). */
    public boolean proves() {
        return this != NOT_FOUND;
    }

    public static HubStatus rankOf(HubStatus s) {
        return s == null ? NOT_FOUND : s;
    }
}
