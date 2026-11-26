package com.horus.bap.payments.application.service;

public class OrderNotFound extends RuntimeException {
    public OrderNotFound(String paymentId) {
        super("Payment order " + paymentId + " not found");
    }
}
