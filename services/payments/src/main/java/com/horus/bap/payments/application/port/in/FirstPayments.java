package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.util.Optional;

/**
 * The first payment of a repeating payment, which is an order from the moment the plan is made (#740). While it waits for its day the
 * customer's stop, skip and new amount hold for it too. A caller locks it before it locks the plan, as the end of an order does, and
 * works in one transaction for both.
 */
public interface FirstPayments {

    /** The first payment while it has not started; empty once it has, or has ended. {@code lock} needs a transaction. */
    Optional<PaymentOrderV2> waiting(String tenantId, String instructionId, boolean lock);

    /** Its day has come or not: the first payment still waits for the customer's code. Read without a lock. */
    boolean waitsForConfirmation(String tenantId, String instructionId);

    /** Ends a waiting first payment, locked by the caller. Nothing was reserved or held, so nothing is given back. */
    void end(PaymentOrderV2 first, String correlationId);

    /** Gives a waiting first payment, locked by the caller, a new amount; {@code proof} is the customer's step-up for a raise, or null. */
    void changeAmount(PaymentOrderV2 first, Money amount, CustomerStepUp.Consumed proof);
}
