package com.horus.bap.ledger.application.service;

/** Raised when the tenant's core close-of-business window is active and policy is REJECT. */
public class CoreClosed extends RuntimeException {

    public CoreClosed(String message) {
        super(message);
    }
}
