package com.horus.bap.ledger.application.port.out;

/** Records a domain event in the same transaction as the state change (outbox). */
public interface EventPublisher {

    void publish(String tenantId, String type, String subject, String correlationId, Object data);
}
