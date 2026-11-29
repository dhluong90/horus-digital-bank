package com.horus.bap.payments.application.service;

public class LimitReservationNotFound extends RuntimeException {
    public LimitReservationNotFound(String reservationId) {
        super("Limit reservation " + reservationId + " not found");
    }
}
