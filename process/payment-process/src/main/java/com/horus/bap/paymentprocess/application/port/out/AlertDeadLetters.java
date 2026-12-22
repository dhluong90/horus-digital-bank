package com.horus.bap.paymentprocess.application.port.out;

/**
 * Parks an alert event that cannot be told to the customer, with the reason and no payload (the body may name a party). A parked row is a
 * dead letter an operator reads and re-publishes; it is also counted ({@code payment.alert_notify.dead{reason}}) so it is never silent.
 */
public interface AlertDeadLetters {

    /** Reason codes: MALFORMED, MISSING_FIELD, BAD_TENANT, BAD_CURRENCY, REJECTED, RETRIES_EXHAUSTED. */
    void park(String tenantId, String eventId, String kind, String reason);

    /** Counts one retry of a transient failure ({@code payment.alert_notify.retry}). */
    void retried();
}
