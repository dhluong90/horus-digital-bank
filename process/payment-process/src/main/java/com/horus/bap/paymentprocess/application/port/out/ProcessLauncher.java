package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.PaymentCase;

/** Starts the {@code payment-order} process for a case. Joins the caller's transaction. */
public interface ProcessLauncher {

    /** Whether the payee of this payment counts as new. Asks another service: call it before the transaction and pass the answer on. */
    boolean payeeNew(PaymentCase paymentCase);

    /**
     * Starts the process and tells it the channel the payment came in on ({@code MOBILE} or {@code WEB}, or null when the
     * sender named none). The limit reservation sends it to payments, where the bank's channel caps apply. Asks no other service.
     *
     * @return the process instance id
     */
    String start(PaymentCase paymentCase, String limitChannel, boolean payeeNew);
}
