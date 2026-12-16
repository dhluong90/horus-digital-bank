package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.OrderReturn;
import java.time.Instant;
import java.util.Optional;

/** The hub return of an order, held until the order settles and then applied (#320). Every query carries the tenant. */
public interface ReturnStore {

    /** False when the order already has a return (held or applied): the second one changes nothing. */
    boolean insert(OrderReturn r);

    Optional<OrderReturn> find(String tenantId, String paymentId);

    void markApplied(String tenantId, String paymentId, Instant at);
}
