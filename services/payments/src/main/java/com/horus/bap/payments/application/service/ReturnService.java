package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.OrderReturnHooks;
import com.horus.bap.payments.application.port.out.ReturnStore;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.domain.model.OrderReturn;
import com.horus.bap.payments.domain.model.OrderReturn.State;
import com.horus.bap.payments.domain.model.Recall;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.util.Optional;

/**
 * A hub return of a settled payment (#320). A return that arrives before the order has settled is kept and applied at settlement
 * (the ranking of ADR-0008: a return only after settlement); the order's primary key makes a second return a no-op. The customer's
 * alert says why in plain words, and says "you asked for it back" when the return answers the customer's own recall.
 */
public class ReturnService implements OrderReturnHooks {

    private final ReturnStore returns;
    private final RecallStore recalls;
    private final AlertService alerts;

    public ReturnService(ReturnStore returns, RecallStore recalls, AlertService alerts) {
        this.returns = returns;
        this.recalls = recalls;
        this.alerts = alerts;
    }

    @Override
    public boolean hold(PaymentOrderV2 order, String eventId, HubUpdate u, Instant now) {
        return returns.insert(new OrderReturn(order.tenantId(), order.paymentId(), eventId, State.HELD, u.hubReference(),
                u.returnReference(), u.recallId(), u.reasonCode(), u.isoReasonCode(), u.hubSequence(), u.statusAt(), now, null));
    }

    @Override
    public Optional<HubUpdate> held(String tenantId, String paymentId) {
        return returns.find(tenantId, paymentId).filter(r -> r.state() == State.HELD).map(r -> new HubUpdate(HubStatus.RETURNED,
                r.hubReference(), r.reasonCode(), r.isoReasonCode(), r.statusAt(), r.hubSequence(), null, r.returnReference(), r.recallId()));
    }

    @Override
    public void applied(PaymentOrderV2 o, HubUpdate u, String eventId, Instant now, String correlationId) {
        if (returns.find(o.tenantId(), o.paymentId()).isEmpty()) {
            returns.insert(new OrderReturn(o.tenantId(), o.paymentId(), eventId, State.APPLIED, u.hubReference(), u.returnReference(),
                    u.recallId(), u.reasonCode(), u.isoReasonCode(), u.hubSequence(), u.statusAt(), now, now));
        } else {
            returns.markApplied(o.tenantId(), o.paymentId(), now);
        }
        boolean recalled = u.recallId() != null || recalls.latestForPayment(o.tenantId(), o.paymentId())
                .map(r -> r.status() == Recall.Status.SENT || r.status() == Recall.Status.ACCEPTED).orElse(false);
        alerts.paymentReturned(o.tenantId(), o.partyId(), o.paymentId(), o.debtorAccountId(), o.amount(), o.creditorDisplayName(),
                u.reasonCode(), recalled, u.returnReference() != null ? u.returnReference() : u.hubReference(),
                u.statusAt() != null ? u.statusAt() : now, correlationId);
    }
}
