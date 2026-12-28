package com.horus.bap.paymentsbff.domain.model;

import java.util.List;

/** The customer's payments that are not on their way yet: held for the bank to call, and to be confirmed by the customer (#304, #716). */
public record PaymentsForCustomer(List<HeldPayment> held, List<PaymentToConfirm> toConfirm) {

    public static final PaymentsForCustomer NONE = new PaymentsForCustomer(List.of(), List.of());

    public PaymentsForCustomer {
        held = List.copyOf(held);
        toConfirm = List.copyOf(toConfirm);
    }
}
