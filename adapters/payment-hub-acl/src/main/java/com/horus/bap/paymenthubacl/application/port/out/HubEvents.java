package com.horus.bap.paymenthubacl.application.port.out;

import java.util.Map;

/** Publishes {@code payment-hub.*.v1} events through the transactional outbox, keyed {@code tenantId:subject}. */
public interface HubEvents {

    /** Call inside the transaction of the state change. {@code subject} is the payment id. */
    void publish(String tenantId, String type, String subject, String correlationId, String uetr, Map<String, Object> data);
}
