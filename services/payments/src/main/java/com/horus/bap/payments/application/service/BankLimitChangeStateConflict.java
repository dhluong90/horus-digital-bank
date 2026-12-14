package com.horus.bap.payments.application.service;

public class BankLimitChangeStateConflict extends RuntimeException {
    public BankLimitChangeStateConflict(String message) {
        super(message);
    }
}
