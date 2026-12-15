package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.CallBackHoldEvents;
import com.horus.bap.payments.domain.model.CallBackHold;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code payments.callback-hold.<held|released|cancelled|expired>.v1}: the payment id, the status, the two times and who decided. The
 * score and the signals are never published, so no consumer can pass them on to a customer.
 */
public class OutboxCallBackHoldEvents implements CallBackHoldEvents {

    private final Outbox outbox;

    public OutboxCallBackHoldEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void changed(CallBackHold h, String correlationId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("paymentId", h.paymentId());
        d.put("status", h.status().name());
        d.put("callBackBy", h.callBackBy().toString());
        d.put("holdExpiresAt", h.holdExpiresAt().toString());
        if (h.decidedBy() != null) {
            d.put("decidedBy", h.decidedBy());
            d.put("decidedAt", h.decidedAt().toString());
        }
        outbox.append(h.tenantId(), "payments.callback-hold." + h.status().name().toLowerCase(java.util.Locale.ROOT) + ".v1", h.paymentId(),
                correlationId, null, d);
    }
}
