package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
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
        if (order.status() == OrderStatus.REJECTED) {
            throw new OrderStateConflict("Payment order " + paymentId + " is REJECTED");
        }
        PaymentOrder done = order.completed(holdId, journalId, clock.instant());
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
        if (order.status() == OrderStatus.COMPLETED) {
            throw new OrderStateConflict("Payment order " + paymentId + " is COMPLETED");
        }
        PaymentOrder done = order.rejected(reasonCode, reasonMessage, clock.instant());
        store.update(done);
        events.orderChanged("payments.order.rejected.v1", done, correlationId);
        return view(done);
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
