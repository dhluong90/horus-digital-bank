package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.domain.model.PaymentOrder;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.SubmissionV2;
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
    public void orderV2Changed(String type, PaymentOrderV2 o, OrderStateV2 previous, String correlationId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", o.paymentId());
        data.put("partyId", o.partyId());
        data.put("paymentType", o.paymentType());
        data.put("status", o.status().name());
        putIfSet(data, "previousStatus", previous == null ? null : previous.name());
        data.put("debtorAccountId", o.debtorAccountId());
        data.put("creditor", creditorSummary(o));
        data.put("amount", Map.of("currency", o.amount().currency().getCurrencyCode(), "amountMinor", o.amount().minorUnits()));
        putIfSet(data, "requestedExecutionDate", o.requestedExecutionDate() == null ? null : o.requestedExecutionDate().toString());
        putIfSet(data, "limitReservationId", o.limitReservationId());
        putIfSet(data, "holdReference", o.holdReference());
        putIfSet(data, "endToEndId", o.endToEndId());
        SubmissionV2 s = o.submission();
        if (s != null) {
            putIfSet(data, "hubReference", s.hubReference());
            putIfSet(data, "hubStatus", s.hubStatus() == null ? null : s.hubStatus().name());
            putIfSet(data, "serviceLevel", s.serviceLevel());
            putIfSet(data, "validUntil", s.validUntil() == null ? null : s.validUntil().toString());
        }
        data.put("hubPending", o.hubPending());
        putIfSet(data, "reasonCode", o.reasonCode());
        putIfSet(data, "isoReasonCode", o.isoReasonCode());
        putIfSet(data, "authMethod", o.authMethod());
        data.put("createdAt", o.createdAt().toString());
        boolean hubDriven = s != null && s.statusAt() != null && o.status().acceptsHubStatus();
        data.put("statusAt", (hubDriven ? s.statusAt() : o.updatedAt()).toString());
        outbox.append(o.tenantId(), type, o.paymentId(), correlationId, o.uetr(), data);
        v1Shadow(type, o, correlationId);
    }

    /** The v1 event of the same meaning, published beside the v2 one until its consumers move (ADR-0009, sunset 2027-03-31). */
    private void v1Shadow(String type, PaymentOrderV2 o, String correlationId) {
        String v1Type;
        String v1Status;
        switch (type) {
            case "payments.order.initiated.v2" -> { v1Type = "payments.order.created.v1"; v1Status = "CREATED"; }
            case "payments.order.settled.v2" -> { v1Type = "payments.order.completed.v1"; v1Status = "COMPLETED"; }
            case "payments.order.failed.v2", "payments.order.rejected.v2" -> { v1Type = "payments.order.rejected.v1"; v1Status = "REJECTED"; }
            default -> { return; }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("paymentId", o.paymentId());
        data.put("status", v1Status);
        data.put("paymentType", o.paymentType());
        data.put("partyId", o.partyId());
        data.put("debtorAccountId", o.debtorAccountId());
        putIfSet(data, "creditorAccountId", o.creditorField("accountNumber"));
        data.put("instructedAmount", Map.of("currency", o.amount().currency().getCurrencyCode(), "amountMinor", o.amount().minorUnits()));
        if (o.reasonCode() != null) {
            data.put("reasonCode", o.reasonCode());
            data.put("reasonMessage", o.reasonMessage() != null ? o.reasonMessage() : o.reasonCode());
        }
        outbox.append(o.tenantId(), v1Type, o.paymentId(), correlationId, o.uetr(), data);
    }

    /** Who receives the money without personal data: the account number masked to its last four digits (AP-20). */
    private static Map<String, Object> creditorSummary(PaymentOrderV2 o) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("kind", o.creditorKind());
        putIfSet(c, "method", o.creditorField("method"));
        String id = o.creditorField("accountNumber") != null ? o.creditorField("accountNumber") : o.creditorField("value");
        putIfSet(c, "maskedIdentifier", id == null ? null : mask(id));
        putIfSet(c, "displayName", o.creditorDisplayName());
        putIfSet(c, "bankCode", o.creditorField("bankCode"));
        putIfSet(c, "billerCode", o.creditorField("billerCode"));
        return c;
    }

    private static String mask(String id) {
        return id.length() <= 4 ? "****" : "*".repeat(Math.min(id.length() - 4, 8)) + id.substring(id.length() - 4);
    }

    private static void putIfSet(Map<String, Object> data, String name, Object value) {
        if (value != null) {
            data.put(name, value);
        }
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
