package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.in.CallBackHoldUseCase;
import com.horus.bap.payments.application.port.out.CallBackHoldEvents;
import com.horus.bap.payments.application.port.out.CallBackHoldStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.CallBackHold;
import com.horus.bap.payments.domain.model.CallBackHold.Status;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The call-back hold of a payment the scam score stopped (#304, D-105). A hold keeps the limit reservation (pinned, so the expiry sweep
 * never frees it) until it is released or ends; a cancel or an expiry releases the reservation in the same transaction as the decision
 * and its audit row. Every change is audited with the actor and written to the outbox. Nothing here mentions the reason to a customer.
 */
public class CallBackHoldService implements CallBackHoldUseCase {

    /** Actor of the expiry written by the system rather than a person. */
    public static final String EXPIRY_ACTOR = "system:hold-expiry";
    static final String EXPIRY_REASON = "Customer not reached before the hold expired";

    private static final Logger LOG = LoggerFactory.getLogger(CallBackHoldService.class);

    private final CallBackHoldStore store;
    private final CallBackHoldEvents events;
    private final OrderLimits limits;
    private final Transactions tx;
    private final Clock clock;

    public CallBackHoldService(CallBackHoldStore store, CallBackHoldEvents events, OrderLimits limits, Transactions tx, Clock clock) {
        this.store = store;
        this.events = events;
        this.limits = limits;
        this.tx = tx;
        this.clock = clock;
    }

    @Override
    public CallBackHold open(Open c) {
        return tx.inTransaction(() -> {
            Instant now = clock.instant();
            if (!c.holdExpiresAt().isAfter(now) || c.callBackBy().isAfter(c.holdExpiresAt())) {
                throw new IllegalArgumentException("the hold must expire in the future and callBackBy cannot be after it");
            }
            CallBackHold hold = new CallBackHold(c.tenantId(), c.paymentId(), c.partyId(), c.reservationId(), c.amount(), c.score(),
                    c.signals(), Status.HELD, now, c.callBackBy(), c.holdExpiresAt(), null, null, null);
            if (!store.insert(hold, c.actor())) {
                return store.find(c.tenantId(), c.paymentId()).orElseThrow();
            }
            limits.pinForSubmission(c.tenantId(), c.reservationId(), c.paymentId());
            events.changed(hold, c.correlationId());
            return hold;
        });
    }

    @Override
    public CallBackHold settle(String tenantId, String paymentId, String correlationId) {
        return tx.inTransaction(() -> {
            CallBackHold hold = store.findForUpdate(tenantId, paymentId).orElseThrow(() -> new CallBackHoldNotFound(paymentId));
            if (hold.isDueAt(store.now())) {
                return end(hold, Status.EXPIRED, EXPIRY_ACTOR, EXPIRY_REASON, correlationId);
            }
            return hold;
        });
    }

    @Override
    public CallBackHold release(Decide c) {
        return tx.inTransaction(() -> {
            CallBackHold hold = heldForDecision(c);
            return end(hold, Status.RELEASED, c.actor(), c.reason(), c.correlationId());
        });
    }

    @Override
    public CallBackHold cancel(Decide c) {
        return tx.inTransaction(() -> {
            CallBackHold hold = heldForDecision(c);
            return end(hold, Status.CANCELLED, c.actor(), c.reason(), c.correlationId());
        });
    }

    @Override
    public CallBackHold get(String tenantId, String paymentId) {
        return store.find(tenantId, paymentId).orElseThrow(() -> new CallBackHoldNotFound(paymentId));
    }

    @Override
    public List<CallBackHold> list(String tenantId, Status status, int limit) {
        return store.list(tenantId, status, limit);
    }

    @Override
    public int expireDue(int batch) {
        int done = 0;
        for (CallBackHold due : store.findDue(store.now(), batch)) {
            try {
                boolean expired = tx.inTransaction(() -> {
                    CallBackHold hold = store.findForUpdate(due.tenantId(), due.paymentId()).orElse(null);
                    if (hold == null || !hold.isDueAt(store.now())) {
                        return false;
                    }
                    end(hold, Status.EXPIRED, EXPIRY_ACTOR, EXPIRY_REASON, "callback-hold-expiry-sweep");
                    return true;
                });
                if (expired) {
                    done++;
                }
            } catch (RuntimeException e) {
                LOG.warn("call-back hold of payment {} (tenant {}) not expired yet: {}", due.paymentId(), due.tenantId(), e.getMessage());
            }
        }
        return done;
    }

    private CallBackHold heldForDecision(Decide c) {
        CallBackHold hold = store.findForUpdate(c.tenantId(), c.paymentId()).orElseThrow(() -> new CallBackHoldNotFound(c.paymentId()));
        if (!hold.isHeld()) {
            throw new CallBackHoldStateConflict("The call-back hold of payment " + c.paymentId() + " is already " + hold.status());
        }
        if (c.actor().equals(hold.partyId()) || (c.actorCustomer() != null && c.actorCustomer().equals(hold.partyId()))) {
            throw new CallBackHoldSelfDecision(c.paymentId());
        }
        if (hold.isDueAt(store.now())) {
            // Past its time the hold is the system's to end (settle or the sweep): an operator cannot release a payment the customer
            // was told is cancelled.
            throw new CallBackHoldStateConflict("The call-back hold of payment " + c.paymentId() + " is past its expiry");
        }
        return hold;
    }

    private CallBackHold end(CallBackHold hold, Status next, String actor, String reason, String correlationId) {
        CallBackHold decided = hold.decided(next, clock.instant(), actor, reason);
        if (!store.decide(decided, actor, reason)) {
            throw new CallBackHoldStateConflict("The call-back hold of payment " + hold.paymentId() + " is no longer held");
        }
        if (next != Status.RELEASED) {
            limits.releaseOnFailure(hold.tenantId(), hold.reservationId(), hold.paymentId(), correlationId);
        }
        events.changed(decided, correlationId);
        return decided;
    }
}
