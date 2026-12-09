package com.horus.bap.paymenthubacl.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.paymenthubacl.application.port.out.HubEvents;
import java.util.Map;

/** Writes CloudEvents to {@code pha_outbox}; the Kafka key is {@code tenantId:paymentId}. */
public final class OutboxHubEvents implements HubEvents {

    private final Outbox outbox;

    public OutboxHubEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publish(String tenantId, String type, String subject, String correlationId, String uetr, Map<String, Object> data) {
        outbox.append(tenantId, type, subject, correlationId == null ? subject : correlationId, uetr, data);
    }
}
