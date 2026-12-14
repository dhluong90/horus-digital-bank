package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CustomerLimitEvents;
import com.horus.bap.payments.domain.model.CustomerLimit;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code payments.customer-limit.<change>.v1}: ids, amounts and times; never the step-up token. The notification flow alerts the customer from these. */
public class OutboxCustomerLimitEvents implements CustomerLimitEvents {

    private final Outbox outbox;

    public OutboxCustomerLimitEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void lowered(CustomerLimit l, Money previous, String correlationId) {
        append("payments.customer-limit.lowered.v1", l, correlationId, l.daily(), previous, null);
    }

    @Override
    public void raiseRequested(CustomerLimit l, String correlationId) {
        append("payments.customer-limit.raise-requested.v1", l, correlationId, l.pending(), l.daily(), l.pendingEffectiveAt() == null
                ? null : l.pendingEffectiveAt().toString());
    }

    @Override
    public void raiseApplied(CustomerLimit l, Money previous, String correlationId) {
        append("payments.customer-limit.raise-applied.v1", l, correlationId, l.daily(), previous, null);
    }

    @Override
    public void raiseCancelled(CustomerLimit l, Money cancelled, String correlationId) {
        append("payments.customer-limit.raise-cancelled.v1", l, correlationId, cancelled, l.daily(), null);
    }

    private void append(String type, CustomerLimit l, String correlationId, Money limit, Money previous, String effectiveAt) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("partyId", l.partyId());
        d.put("limitType", l.limitType());
        d.put("limit", money(limit));
        if (previous != null) {
            d.put("previousLimit", money(previous));
        }
        if (effectiveAt != null) {
            d.put("effectiveAt", effectiveAt);
        }
        if (l.pendingAuthRef() != null && type.endsWith("raise-requested.v1")) {
            d.put("authorisationRef", l.pendingAuthRef());
        }
        outbox.append(l.tenantId(), type, l.partyId() + ":" + l.limitType(), correlationId, null, d);
    }

    private static Map<String, Object> money(Money m) {
        return Map.of("currency", m.currency().getCurrencyCode(), "amountMinor", m.minorUnits());
    }
}
