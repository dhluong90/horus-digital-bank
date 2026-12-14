package com.horus.bap.payments.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.CustomerLimit;

/** Writes the customer limit events to the outbox in the transaction of the change. The notification flow turns them into the customer's alert. */
public interface CustomerLimitEvents {

    void lowered(CustomerLimit limit, Money previous, String correlationId);

    void raiseRequested(CustomerLimit limit, String correlationId);

    void raiseApplied(CustomerLimit limit, Money previous, String correlationId);

    void raiseCancelled(CustomerLimit limit, Money cancelled, String correlationId);
}
