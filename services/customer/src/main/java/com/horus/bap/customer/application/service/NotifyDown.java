package com.horus.bap.customer.application.service;

public class NotifyDown extends RuntimeException {
    public NotifyDown(String message, Throwable cause) {
        super(message, cause);
    }
}
