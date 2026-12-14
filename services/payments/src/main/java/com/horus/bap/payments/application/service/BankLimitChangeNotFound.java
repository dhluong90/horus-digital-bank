package com.horus.bap.payments.application.service;

public class BankLimitChangeNotFound extends RuntimeException {
    public BankLimitChangeNotFound(String changeId) {
        super("Bank limit change " + changeId + " not found");
    }
}
