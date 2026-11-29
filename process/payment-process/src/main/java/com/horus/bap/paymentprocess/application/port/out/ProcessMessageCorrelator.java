package com.horus.bap.paymentprocess.application.port.out;

import java.util.Map;

/** Outbound port to correlate an inbound domain event to a waiting process message catch (W98). */
public interface ProcessMessageCorrelator {

    enum CorrelationOutcome {
        DELIVERED,
        NOT_CORRELATED
    }

    CorrelationOutcome correlate(
            String tenantId,
            String messageName,
            String correlationKey,
            Map<String, Object> variables,
            String idempotencyKey);
}
