package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.util.Optional;

/** What the order needs around a hub return (#320): hold an early one, and tell the customer when one is applied. */
public interface OrderReturnHooks {

    /** Keeps the return of an order that has not settled yet. False when the order already has one. */
    boolean hold(PaymentOrderV2 order, String eventId, HubUpdate update, Instant now);

    /** The held return of an order that has just settled, if any. */
    Optional<HubUpdate> held(String tenantId, String paymentId);

    /** The order is RETURNED: mark the return applied and raise the customer's alert. */
    void applied(PaymentOrderV2 returned, HubUpdate update, String eventId, Instant now, String correlationId);
}
