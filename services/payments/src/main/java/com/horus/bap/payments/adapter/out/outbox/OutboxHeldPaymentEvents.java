package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.HeldPaymentEvents;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code payments.held-payment-decision.<proposed|approved|rejected|lapsed>.v1}: ids, states and times only. The operators' reasons and the
 * customer id stay out, because the customer channel reads this topic too.
 */
public class OutboxHeldPaymentEvents implements HeldPaymentEvents {

    private final Outbox outbox;

    public OutboxHeldPaymentEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void changed(HeldPaymentDecision d, String correlationId) {
        String verb = switch (d.status()) {
            case PENDING_APPROVAL -> "proposed";
            case APPROVED -> "approved";
            case REJECTED -> "rejected";
            case LAPSED -> "lapsed";
        };
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("decisionId", d.decisionId());
        data.put("paymentId", d.paymentId());
        data.put("outcome", d.outcome().name());
        data.put("decisionStatus", d.status().name());
        data.put("proposedBy", d.proposedBy().id());
        if (d.decidedBy() != null) {
            data.put("decidedBy", d.decidedBy().id());
        }
        data.put("holdEndsAt", d.holdEndsAt().toString());
        data.put("version", d.version());
        outbox.append(d.tenantId(), "payments.held-payment-decision." + verb + ".v1", d.paymentId(), correlationId, null, data);
    }
}
