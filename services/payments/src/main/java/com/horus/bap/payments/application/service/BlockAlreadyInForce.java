package com.horus.bap.payments.application.service;

/** The customer already has a block that stops this payment type (#666). */
public class BlockAlreadyInForce extends RuntimeException {
    public BlockAlreadyInForce() {
        super("This customer is already blocked for this.");
    }
}
