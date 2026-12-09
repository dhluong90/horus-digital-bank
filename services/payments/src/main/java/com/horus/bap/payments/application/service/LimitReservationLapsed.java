package com.horus.bap.payments.application.service;

/** The order's limit reservation ended before the payment was handed to the hub, so it may not be sent. */
public class LimitReservationLapsed extends RuntimeException {
    public LimitReservationLapsed(String reservationId, String status) {
        super("Limit reservation " + reservationId + " is " + status + "; reserve the limit again before submitting.");
    }
}
