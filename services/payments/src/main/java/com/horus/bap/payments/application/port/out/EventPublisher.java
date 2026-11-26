package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.PaymentOrder;

/** Records an order event in the same transaction as the state change. */
public interface EventPublisher {

    void orderChanged(String type, PaymentOrder order, String correlationId);
}
