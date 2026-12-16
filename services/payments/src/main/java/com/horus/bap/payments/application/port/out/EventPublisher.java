package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.PaymentOrder;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.util.Map;

/** Records an order or control event in the same transaction as the state change. */
public interface EventPublisher {

    void orderChanged(String type, PaymentOrder order, String correlationId);

    /**
     * One v2 lifecycle event ({@code payments.order.<event>.v2}, {@code authorised.v3}); the v1 event of the same meaning is
     * published beside it while v1 consumers remain (ADR-0009).
     */
    void orderV2Changed(String type, PaymentOrderV2 order, OrderStateV2 previous, String correlationId);

    void controlChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data);

    /** A standing instruction changed ({@code payments.standing-instruction.<event>.v1}); the same outbox as the other control events. */
    default void standingInstructionChanged(String type, String tenantId, String instructionId, String correlationId,
                                            Map<String, Object> data) {
        controlChanged(type, tenantId, instructionId, correlationId, data);
    }

    void limitChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data);
}
