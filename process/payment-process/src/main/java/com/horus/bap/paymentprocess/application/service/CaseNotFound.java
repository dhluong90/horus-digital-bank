package com.horus.bap.paymentprocess.application.service;

public class CaseNotFound extends RuntimeException {
    public CaseNotFound(String paymentId) {
        super("Payment " + paymentId + " not found");
    }
}
