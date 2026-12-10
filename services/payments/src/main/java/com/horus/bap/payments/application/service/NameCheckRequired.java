package com.horus.bap.payments.application.service;

/** The payment type requires a confirmed name check and the order has none that counts; a record-mode lookup never counts. Carries no caller input by construction: the message is fixed (#364). */
public final class NameCheckRequired extends RuntimeException {
    public NameCheckRequired() {
        super("This payment needs a confirmed name check.", null, false, false);
    }
}
