package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderUseCase;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderStore;
import com.horus.bap.payments.domain.model.OrderStatus;
import com.horus.bap.payments.domain.model.PaymentOrder;
import java.time.Clock;
import java.time.ZoneId;

/** The order lifecycle. Idempotent replay of a whole request is done in front of this class. */
public class OrderService implements OrderUseCase {

    private final OrderStore store;
    private final EventPublisher events;
    private final Clock clock;
    private final ZoneId businessZone;

    public OrderService(OrderStore store, EventPublisher events, Clock clock, ZoneId businessZone) {
        this.store = store;
        this.events = events;
        this.clock = clock;
        this.businessZone = businessZone;
    }

    @Override
    public Created create(Create c) {
        if (store.find(c.tenantId(), c.paymentId()).isPresent()) {
            throw new OrderStateConflict("Payment order " + c.paymentId() + " already exists");
        }
        PaymentOrder order = PaymentOrder.create(c.tenantId(), c.paymentId(), c.paymentType(), c.partyId(), c.debtorAccountId(),
                c.creditorAccountId(), c.amount(), c.remittanceInformation(), c.endToEndId(), c.uetr(),
                clock.instant().atZone(businessZone).toLocalDate(), clock.instant());
        store.insert(order);
        events.orderChanged("payments.order.created.v1", order, c.correlationId());
        return view(order);
    }

    @Override
    public Created complete(String tenantId, String paymentId, String holdId, String journalId, String correlationId) {
        PaymentOrder order = store.findForUpdate(tenantId, paymentId).orElseThrow(() -> new OrderNotFound(paymentId));
        if (order.status() == OrderStatus.COMPLETED) {
            return view(order);
        }
        PaymentOrder done;
        try {
            done = order.completed(holdId, journalId, clock.instant());
        } catch (IllegalStateException e) {
            throw new OrderStateConflict(e.getMessage());
        }
        store.update(done);
        events.orderChanged("payments.order.completed.v1", done, correlationId);
        return view(done);
    }

    @Override
    public Created reject(String tenantId, String paymentId, String reasonCode, String reasonMessage, String correlationId) {
        PaymentOrder order = store.findForUpdate(tenantId, paymentId).orElseThrow(() -> new OrderNotFound(paymentId));
        if (order.status() == OrderStatus.REJECTED) {
            return view(order);
        }
        PaymentOrder done;
        try {
            done = order.rejected(reasonCode, reasonMessage, clock.instant());
        } catch (IllegalStateException e) {
            throw new OrderStateConflict(e.getMessage());
        }
        store.update(done);
        events.orderChanged("payments.order.rejected.v1", done, correlationId);
        return view(done);
    }

    @Override
    public Created requestAuthorisation(String tenantId, String paymentId, String correlationId) {
        PaymentOrder order = store.findForUpdate(tenantId, paymentId).orElseThrow(() -> new OrderNotFound(paymentId));
        if (order.status() == OrderStatus.PENDING_AUTH) {
            return view(order);
        }
        PaymentOrder updated;
        try {
            updated = order.requestAuthorisation();
        } catch (IllegalStateException e) {
            throw new OrderStateConflict(e.getMessage());
        }
        store.update(updated);
        events.orderChanged("payments.order.authorisation-requested.v1", updated, correlationId);
        return view(updated);
    }

    @Override
    public Created authorise(String tenantId, String paymentId, String authorisationRef, String authMethod, String correlationId) {
        PaymentOrder order = store.findForUpdate(tenantId, paymentId).orElseThrow(() -> new OrderNotFound(paymentId));
        if (order.authorisedAt() != null) {
            return view(order);
        }
        if (order.status() == OrderStatus.PENDING_AUTH) {
            // #381 S3: an order waiting for the customer's step-up is not authorised on a caller's word; v1 has no sign path.
            throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Step-up required",
                    "Order " + paymentId + " waits for the customer's step-up; v1 cannot record it. Use Payment Orders v2 and :sign.");
        }
        PaymentOrder updated;
        try {
            updated = order.authorised(authorisationRef, authMethod, clock.instant());
        } catch (IllegalStateException e) {
            throw new OrderStateConflict(e.getMessage());
        }
        store.update(updated);
        events.orderChanged("payments.order.authorised.v1", updated, correlationId);
        return view(updated);
    }

    @Override
    public Created get(String tenantId, String paymentId) {
        return view(store.find(tenantId, paymentId).orElseThrow(() -> new OrderNotFound(paymentId)));
    }

    private Created view(PaymentOrder order) {
        Money live = store.liveTotal(order.tenantId(), order.partyId(), order.paymentType(), order.businessDate(),
                order.amount().currency().getCurrencyCode());
        // A rejected order no longer counts, so its projection adds it back to show what it would have been.
        Money projected = order.status() == OrderStatus.REJECTED ? live.plus(order.amount()) : live;
        return new Created(order, projected);
    }
}
