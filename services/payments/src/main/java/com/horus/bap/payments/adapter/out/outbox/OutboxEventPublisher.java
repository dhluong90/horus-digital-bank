package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.util.LinkedHashMap;
import java.util.Map;

public class OutboxEventPublisher implements EventPublisher {

    private final Outbox outbox;

    public OutboxEventPublisher(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void orderChanged(String type, PaymentOrder o, String correlationId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", o.paymentId());
        data.put("status", o.status().name());
        data.put("paymentType", o.paymentType());
        data.put("partyId", o.partyId());
        data.put("debtorAccountId", o.debtorAccountId());
        data.put("creditorAccountId", o.creditorAccountId());
        data.put("instructedAmount", Map.of("currency", o.amount().currency().getCurrencyCode(), "amountMinor", o.amount().minorUnits()));
        if (o.holdId() != null) {
            data.put("holdId", o.holdId());
        }
        if (o.journalId() != null) {
            data.put("journalId", o.journalId());
        }
        if (o.reasonCode() != null) {
            data.put("reasonCode", o.reasonCode());
            data.put("reasonMessage", o.reasonMessage());
        }
        if (o.authorisedAt() != null) {
            data.put("authorisedAt", o.authorisedAt().toString());
        }
        if (o.authorisationRef() != null) {
            data.put("authorisationRef", o.authorisationRef());
        }
        if (o.authMethod() != null) {
            data.put("authMethod", o.authMethod());
        }
        outbox.append(o.tenantId(), type, o.paymentId(), correlationId, o.uetr(), data);
    }

    @Override
    public void controlChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data) {
        outbox.append(tenantId, type, subjectId, correlationId, null, data);
    }

    @Override
    public void limitChanged(String type, String tenantId, String subjectId, String correlationId, Map<String, Object> data) {
        outbox.append(tenantId, type, subjectId, correlationId, null, data);
    }
}
