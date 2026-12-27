package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.function.Consumer;

/** Fan-out of payment news to the customers who are listening. Nothing is stored or replayed. */
public interface PaymentUpdates {

    /** Calls the listener for each finished payment of this tenant and customer, until the returned handle is closed. */
    default AutoCloseable subscribe(String tenantId, String customerId, Consumer<PaymentStatus> listener) {
        return subscribe(tenantId, customerId, listener, paymentId -> { });
    }

    /** The same, and calls {@code onTracking} with the payment id each time the tracking of an overseas payment has something new (#659). */
    AutoCloseable subscribe(String tenantId, String customerId, Consumer<PaymentStatus> listener, Consumer<String> onTracking);

    void publish(String tenantId, String customerId, PaymentStatus status);

    void publishTracking(String tenantId, String customerId, String paymentId);

    /** True while at least one stream of this customer is open here. */
    boolean isListening(String tenantId, String customerId);
}
