package com.horus.bap.customer.application.port.out;

public interface EventPublisher {

    void publish(String tenantId, String type, String subject, String correlationId, Object data);
}
