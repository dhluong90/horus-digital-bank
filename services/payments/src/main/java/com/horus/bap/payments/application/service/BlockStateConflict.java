package com.horus.bap.payments.application.service;

public class BlockStateConflict extends RuntimeException {
    public BlockStateConflict(String message) {
        super(message);
    }
}
