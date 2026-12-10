package com.horus.bap.payments.application.service;

public class AccountNotFound extends RuntimeException {
    public AccountNotFound(String accountId) {
        super("Account " + accountId + " not found");
    }
}
