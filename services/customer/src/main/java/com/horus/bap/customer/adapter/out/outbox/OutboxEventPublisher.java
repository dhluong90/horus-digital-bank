package com.horus.bap.customer.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.customer.application.port.out.EventPublisher;

public class OutboxEventPublisher implements EventPublisher {

    private final Outbox outbox;

    public OutboxEventPublisher(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(String tenantId, String type, String subject, String correlationId, Object data) {
        outbox.append(tenantId, type, subject, correlationId, null, data);
    }
}
