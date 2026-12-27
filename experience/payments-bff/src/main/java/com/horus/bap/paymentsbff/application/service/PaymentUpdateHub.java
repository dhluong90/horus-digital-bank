package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class PaymentUpdateHub implements PaymentUpdates {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentUpdateHub.class);

    private record Listener(String tenantId, String customerId, Consumer<PaymentStatus> onStatus, Consumer<String> onTracking) {

        boolean isFor(String tenant, String customer) {
            return tenantId.equals(tenant) && customerId.equals(customer);
        }
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    @Override
    public AutoCloseable subscribe(String tenantId, String customerId, Consumer<PaymentStatus> listener, Consumer<String> onTracking) {
        Listener l = new Listener(tenantId, customerId, listener, onTracking);
        listeners.add(l);
        return () -> listeners.remove(l);
    }

    @Override
    public void publish(String tenantId, String customerId, PaymentStatus status) {
        send(tenantId, customerId, l -> l.onStatus().accept(status));
    }

    @Override
    public void publishTracking(String tenantId, String customerId, String paymentId) {
        send(tenantId, customerId, l -> l.onTracking().accept(paymentId));
    }

    @Override
    public boolean isListening(String tenantId, String customerId) {
        return listeners.stream().anyMatch(l -> l.isFor(tenantId, customerId));
    }

    private void send(String tenantId, String customerId, Consumer<Listener> message) {
        for (Listener l : listeners) {
            if (l.isFor(tenantId, customerId)) {
                try {
                    message.accept(l);
                } catch (RuntimeException e) {
                    LOG.debug("listener failed, dropping it: {}", e.toString());
                    listeners.remove(l);
                }
            }
        }
    }
}
