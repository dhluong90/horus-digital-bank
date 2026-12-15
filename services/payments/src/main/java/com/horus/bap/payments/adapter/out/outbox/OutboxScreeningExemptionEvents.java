package com.horus.bap.payments.adapter.out.outbox;

import com.horus.bap.commons.events.Outbox;
import com.horus.bap.payments.application.port.out.ScreeningExemptionEvents;
import com.horus.bap.payments.domain.model.ScreeningExemption;
import java.util.LinkedHashMap;
import java.util.Map;

/** {@code payments.order.screening-exempted.v1}: the payment, the customer, both accounts, the rule and the product allow-list in force. */
public class OutboxScreeningExemptionEvents implements ScreeningExemptionEvents {

    private final Outbox outbox;

    public OutboxScreeningExemptionEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    @Override
    public void exempted(ScreeningExemption e) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("paymentId", e.paymentId());
        d.put("screening", e.screening());
        d.put("customerId", e.customerId());
        d.put("debtorAccountId", e.debtorAccountId());
        d.put("creditorAccountId", e.creditorAccountId());
        d.put("paymentType", e.paymentType());
        d.put("ruleId", e.ruleId());
        d.put("ownAccountProducts", e.ownAccountProducts());
        outbox.append(e.tenantId(), "payments.order.screening-exempted.v1", e.paymentId(), e.correlationId(), null, d);
    }
}
