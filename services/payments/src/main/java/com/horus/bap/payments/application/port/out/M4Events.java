package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.PaymentAlert;
import com.horus.bap.payments.domain.model.Recall;

/**
 * Writes the recall and alert events to the outbox in the transaction of the change (#319, #320, #321). The evidence of a recall,
 * the payer's note and a name that is not masked never go in an event.
 */
public interface M4Events {

    /** @param type one of {@code requested}, {@code approved}, {@code rejected}, {@code sent}, {@code accepted}, {@code refused},
     *             {@code stuck} (approved, but the hub did not take it after the allowed attempts) */
    void recall(String type, Recall r, String correlationId);

    void alertRaised(PaymentAlert a, String correlationId);
}
