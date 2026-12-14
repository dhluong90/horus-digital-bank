package com.horus.bap.payments.application.service;

public class KillSwitchChangeNotFound extends RuntimeException {
    public KillSwitchChangeNotFound(String changeId) {
        super("Kill switch change " + changeId + " not found");
    }
}
