package com.horus.bap.payments.application.service;

import com.horus.bap.payments.application.port.out.HeldPaymentDecisionStore;
import com.horus.bap.payments.application.port.out.HeldPaymentEvents;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import java.time.Instant;

/** Stores each step of a decision on a held payment with its audit row and event, in the caller's transaction (#676, D-149). */
public class HeldPaymentSteps {

    private static final Person SYSTEM = new Person("system", "system");

    private final HeldPaymentDecisionStore store;
    private final HeldPaymentStore holds;
    private final HeldPaymentEvents events;

    public HeldPaymentSteps(HeldPaymentDecisionStore store, HeldPaymentStore holds, HeldPaymentEvents events) {
        this.store = store;
        this.holds = holds;
        this.events = events;
    }

    void save(HeldPaymentDecision d) {
        if (!store.update(d)) {
            throw new ControlVersionConflict("Decision " + d.decisionId() + " changed concurrently");
        }
    }

    void record(HeldPaymentDecision d, Person actor, String role, String detail, Instant now, String correlationId) {
        store.audit(d, actor, role, detail, now);
        events.changed(d, correlationId);
    }

    /** The payment left the hold, or is held anew: a proposal still waiting can no longer be decided. */
    void lapseWaiting(String tenantId, String paymentId, String correlationId) {
        store.findWaitingForUpdate(tenantId, paymentId).ifPresent(d -> {
            Instant now = holds.now();
            HeldPaymentDecision lapsed = d.lapsed(now);
            save(lapsed);
            record(lapsed, SYSTEM, "SYSTEM", null, now, correlationId);
        });
    }
}
