package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.function.Consumer;

/** Fan-out of finished payments to the customers who are listening. Nothing is stored or replayed. */
public interface PaymentUpdates {

    /** Calls the listener for each finished payment of this tenant and customer, until the returned handle is closed. */
    AutoCloseable subscribe(String tenantId, String customerId, Consumer<PaymentStatus> listener);

    void publish(String tenantId, String customerId, PaymentStatus status);
}
