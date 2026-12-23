package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.MandateEvents;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.MandateDebit;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@code payments.mandate.*.v1} and {@code payments.mandate-debit.advised.v1}, keyed by the mandate. They carry the organisation
 * and the account, never the customer's reference with the organisation or a step-up token.
 */
public class OutboxMandateEvents implements MandateEvents {

    private final Outbox outbox;

    public OutboxMandateEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void approved(String tenantId, Mandate m, String authorisationRef, String correlationId) {
        Map<String, Object> d = facts(m);
        d.put("authorisationRef", authorisationRef);
        append(tenantId, m, "payments.mandate.approved.v1", d, correlationId);
    }

    @Override
    public void rejected(String tenantId, Mandate m, String correlationId) {
        append(tenantId, m, "payments.mandate.rejected.v1", facts(m), correlationId);
    }

    @Override
    public void limitChanged(String tenantId, Mandate m, Money previous, String authorisationRef, String correlationId) {
        Map<String, Object> d = facts(m);
        d.put("previousLimit", money(previous));
        if (authorisationRef != null) {
            d.put("authorisationRef", authorisationRef);
        }
        append(tenantId, m, "payments.mandate.limit-changed.v1", d, correlationId);
    }

    @Override
    public void cancelled(String tenantId, Mandate m, String authorisationRef, String correlationId) {
        Map<String, Object> d = facts(m);
        d.put("authorisationRef", authorisationRef);
        append(tenantId, m, "payments.mandate.cancelled.v1", d, correlationId);
    }

    @Override
    public void requested(String tenantId, Mandate m, String correlationId) {
        Map<String, Object> d = facts(m);
        d.put("requestExpiresAt", m.requestExpiresAt() == null ? null : m.requestExpiresAt().toString());
        outbox.append(tenantId, "payments.mandate.requested.v1", m.mandateId(), correlationId, null, d);
    }

    @Override
    public void ended(String tenantId, Mandate m, String endedBy, String correlationId) {
        Map<String, Object> d = facts(m);
        d.put("endedBy", endedBy);
        outbox.append(tenantId, "payments.mandate.ended.v1", m.mandateId(), correlationId, null, d);
    }

    @Override
    public void debitAdvised(MandateDebit x, String correlationId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("debitId", x.debitId());
        d.put("mandateId", x.mandateId());
        d.put("partyId", x.customerId());
        d.put("amount", money(x.amount()));
        d.put("outcome", x.outcome());
        if (x.reasonCode() != null) {
            d.put("reasonCode", x.reasonCode());
        }
        if (x.disputeClaim()) {
            d.put("disputeClaim", true);
        }
        d.put("advisedAt", x.advisedAt().toString());
        outbox.append(x.tenantId(), "payments.mandate-debit.advised.v1", x.mandateId(), correlationId, null, d);
    }

    private void append(String tenantId, Mandate m, String type, Map<String, Object> data, String correlationId) {
        outbox.append(tenantId, type, m.mandateId(), correlationId, null, data);
    }

    private static Map<String, Object> facts(Mandate m) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("mandateId", m.mandateId());
        d.put("partyId", m.customerId());
        d.put("accountId", m.accountId());
        d.put("billerId", m.billerId());
        d.put("billerName", m.billerName());
        d.put("status", m.status().name());
        if (m.perDebitLimit() != null) {
            d.put("perDebitLimit", money(m.perDebitLimit()));
        }
        return d;
    }

    private static Map<String, Object> money(Money m) {
        return Map.of("currency", m.currency().getCurrencyCode(), "amountMinor", m.minorUnits());
    }
}
