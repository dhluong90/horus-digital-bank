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

    private record Listener(String tenantId, String customerId, Consumer<PaymentStatus> sink) {
    }

    private final List<Listener> listeners = new CopyOnWriteArrayList<>();

    @Override
    public AutoCloseable subscribe(String tenantId, String customerId, Consumer<PaymentStatus> listener) {
        Listener l = new Listener(tenantId, customerId, listener);
        listeners.add(l);
        return () -> listeners.remove(l);
    }

    @Override
    public void publish(String tenantId, String customerId, PaymentStatus status) {
        for (Listener l : listeners) {
            if (l.tenantId().equals(tenantId) && l.customerId().equals(customerId)) {
                try {
                    l.sink().accept(status);
                } catch (RuntimeException e) {
                    LOG.debug("listener failed, dropping it: {}", e.toString());
                    listeners.remove(l);
                }
            }
        }
    }
}
