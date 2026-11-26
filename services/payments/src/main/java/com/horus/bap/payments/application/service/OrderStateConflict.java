package com.horus.bap.payments.application.service;

public class OrderStateConflict extends RuntimeException {
    public OrderStateConflict(String message) {
        super(message);
    }
}
