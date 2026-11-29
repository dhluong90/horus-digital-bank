package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.PaymentOrder;
import java.util.Map;

/** Records an order or control event in the same transaction as the state change. */
public interface EventPublisher {

    void orderChanged(String type, PaymentOrder order, String correlationId);

    void controlChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data);

    void limitChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data);
}
