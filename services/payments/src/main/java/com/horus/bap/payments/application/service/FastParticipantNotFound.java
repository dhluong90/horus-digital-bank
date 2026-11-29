package com.horus.bap.payments.application.service;

public class FastParticipantNotFound extends RuntimeException {
    public FastParticipantNotFound(String bankCode) {
        super("FAST participant " + bankCode + " not found");
    }
}
