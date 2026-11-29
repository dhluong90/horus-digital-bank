package com.horus.bap.payments.application.service;

public class BillerNotFound extends RuntimeException {
    public BillerNotFound(String billerCode) {
        super("Biller " + billerCode + " not found");
    }
}
