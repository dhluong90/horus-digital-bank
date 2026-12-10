package com.horus.bap.payments.application.service;

/** The method is not a method of the tenant's profile that this call can use (contract {@code PAYMENT_METHOD_UNKNOWN}). */
public final class PaymentMethodUnknown extends RuntimeException {
    public PaymentMethodUnknown() {
        super("The payment method is not known.", null, false, false);
    }
}
