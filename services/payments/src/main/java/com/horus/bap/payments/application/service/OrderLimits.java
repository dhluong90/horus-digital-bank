package com.horus.bap.payments.application.service;

/**
 * How a Payment Order v2 ends its daily limit reservation. Each call runs in the transaction of the order's state change,
 * so the order and the limit counter never disagree (B1 of #282). An order without a reservation, or one this service does
 * not hold, is left alone.
 */
public interface OrderLimits {

    /**
     * The customer is asked to confirm (#716): the reservation is pinned, so it lasts as long as the wait does. Only the order's outcome,
     * or an explicit release, ends it then.
     *
     * @throws LimitReservationLapsed when it already ended, is not known, or belongs to another payment or party
     */
    default void pinWhileWaiting(String tenantId, String reservationId, String paymentId, String partyId) {
        pinForSubmission(tenantId, reservationId, paymentId);
    }

    /** The submission is claimed: the reservation is pinned so the expiry sweep cannot give its amount back. */
    void pinForSubmission(String tenantId, String reservationId, String paymentId);

    /** The order settled: the reservation becomes CONSUMED and stays in the counter for the business day. */
    void consumeOnSettlement(String tenantId, String reservationId, String paymentId, String correlationId);

    /** The order failed, was rejected or expired: a reservation still held is released. */
    void releaseOnFailure(String tenantId, String reservationId, String paymentId, String correlationId);
}
