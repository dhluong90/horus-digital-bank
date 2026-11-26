package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.domain.model.PaymentCase;

/** Starts the {@code payment-order} process for a case. Joins the caller's transaction. */
public interface ProcessLauncher {

    /** @return the process instance id */
    String start(PaymentCase paymentCase);
}
