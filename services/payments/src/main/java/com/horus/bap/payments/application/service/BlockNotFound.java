package com.horus.bap.payments.application.service;

public class BlockNotFound extends RuntimeException {
    public BlockNotFound(String blockId) {
        super("Payment block " + blockId + " not found");
    }
}
