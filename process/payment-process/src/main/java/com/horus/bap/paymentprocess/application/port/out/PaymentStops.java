package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/** The stops {@code payments} keeps: a payment type switched off, digital payments frozen for a customer, and an operator block (#674). */
public interface PaymentStops {

    /** The refusal code of the stop that applies, in the order payments applies them when an order is made; empty when none does. */
    Optional<String> find(String tenantId, String partyId, String paymentType);
}
