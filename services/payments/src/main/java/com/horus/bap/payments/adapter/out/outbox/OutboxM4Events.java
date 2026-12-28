package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.domain.model.PaymentAlert;
import com.horus.bap.payments.domain.model.Recall;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code payments.recall.<change>.v1} and {@code payments.alert.raised.v1}. Ids, state and masked names; never the evidence or a note. */
public class OutboxM4Events implements M4Events {

    private final Outbox outbox;

    public OutboxM4Events(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void recall(String type, Recall r, String correlationId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("recallId", r.recallId());
        d.put("paymentId", r.paymentId());
        d.put("partyId", r.partyId());
        d.put("status", r.status().name());
        d.put("reason", r.reason());
        d.put("caseReference", r.caseReference());
        put(d, "refusalCode", r.refusalCode());
        put(d, "requestedAt", r.requestedAt() == null ? null : r.requestedAt().toString());
        put(d, "decidedAt", r.decidedAt() == null ? null : r.decidedAt().toString());
        put(d, "answeredAt", r.answeredAt() == null ? null : r.answeredAt().toString());
        outbox.append(r.tenantId(), "payments.recall." + type + ".v1", r.recallId(), correlationId, null, d);
    }

    @Override
    public void alertRaised(PaymentAlert a, String correlationId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("alertId", a.alertId());
        d.put("partyId", a.partyId());
        d.put("kind", a.kind().contractKind());
        put(d, "topic", a.kind().topic());
        put(d, "paymentId", a.paymentId());
        put(d, "accountId", a.accountId());
        if (a.amount() != null) {
            d.put("amount", Map.of("currency", a.amount().currency().getCurrencyCode(), "amountMinor", a.amount().minorUnits()));
        }
        put(d, "counterpartyNameMasked", a.counterparty());
        put(d, "reasonCode", a.reasonCode());
        put(d, "entryReference", a.entryReference());
        d.put("title", a.title());
        d.put("body", a.body());
        d.put("createdAt", a.createdAt().toString());
        outbox.append(a.tenantId(), "payments.alert.raised.v1", a.alertId(), correlationId, null, d);
    }

    private static void put(Map<String, Object> d, String k, Object v) {
        if (v != null) {
            d.put(k, v);
        }
    }
}
