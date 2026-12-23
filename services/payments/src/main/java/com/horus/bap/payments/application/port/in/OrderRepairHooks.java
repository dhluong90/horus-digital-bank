package com.horus.bap.payments.application.port.in;

/** What the order tells the repair queue (#328): it became UNKNOWN, or it left UNKNOWN. Called inside the order's own transaction. */
public interface OrderRepairHooks {

    /** The order's outcome is not known: open a repair case, once. {@code reasonCode} may be null. */
    void orderUnknown(String tenantId, String paymentId, String reasonCode, String correlationId);

    /** The order is no longer UNKNOWN (the hub told us, or a repair resolved it): close any case still waiting. */
    void orderLeftUnknown(String tenantId, String paymentId, String correlationId);
}
