package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase;
import com.horus.bap.payments.application.port.in.OrderHoldHooks;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Step;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Transition;
import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.application.port.out.HeldPaymentEvents;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Hold;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Outcome;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Two people decide a payment held for a check: one proposes, a different one approves, and the payment moves in the transaction of the
 * approval (D-148, D-149).
 *
 * <p>Every command locks the order row first and the decision second. A move of the order from elsewhere takes the same order row and then
 * lapses the waiting proposal through {@link OrderHoldHooks}, so of an approval and an expiry that arrive together exactly one takes effect.
 */
public class HeldPaymentService implements HeldPaymentUseCase, OrderHoldHooks {

    /** What a refused order shows. The operators' reason is never put on the order, because the order is read by the customer channel. */
    private static final String REFUSED = "PAYMENT_BLOCKED";
    private static final Person SYSTEM = new Person("system", "system");

    private final HeldPaymentStore store;
    private final HeldPaymentEvents events;
    private final OrderV2Store orders;
    private final OrderV2UseCase transitions;
    private final Duration holdTime;

    public HeldPaymentService(HeldPaymentStore store, HeldPaymentEvents events, OrderV2Store orders, OrderV2UseCase transitions,
                              Duration holdTime) {
        this.store = store;
        this.events = events;
        this.orders = orders;
        this.transitions = transitions;
        this.holdTime = holdTime;
    }

    @Override
    public View propose(Propose c) {
        OpsActor maker = require(c.maker(), OpsRole.MAKER);
        PaymentOrderV2 order = orders.findForUpdate(c.tenantId(), c.paymentId())
                .orElseThrow(() -> new OrderNotFound(c.paymentId()));
        requireNotParty(c.maker(), order);
        Instant now = store.now();
        Hold hold = requireHeld(order, now);
        HeldPaymentDecision proposed = HeldPaymentDecision.propose(c.tenantId(), Ulid.prefixed("hpd"), c.paymentId(), c.outcome(), c.reason(),
                personOf(maker), hold, now);
        if (!store.insert(proposed)) {
            throw ProblemException.conflict("HELD_PAYMENT_DECISION_WAITING", "A proposal for payment " + c.paymentId()
                    + " already waits for a second person.");
        }
        record(proposed, proposed.proposedBy(), OpsRole.MAKER.name(), c.reason(), now, c.correlationId());
        return view(proposed, now);
    }

    @Override
    public View approve(Decide c) {
        Locked locked = lock(c);
        Instant now = locked.now();
        HeldPaymentDecision approved = locked.decision().approved(personOf(c.checker().person()), now);
        save(approved);
        record(approved, approved.decidedBy(), OpsRole.CHECKER.name(), approved.reason(), now, c.correlationId());
        // The decision is stored as APPROVED before the order moves, so the hook below finds no waiting proposal to lapse.
        Transition move = approved.outcome() == Outcome.RELEASE ? Transition.of(Step.CLEAR_REVIEW)
                : new Transition(Step.BLOCK, REFUSED, null, null);
        transitions.transition(c.tenantId(), approved.paymentId(), move, c.correlationId());
        return view(approved, now);
    }

    @Override
    public View reject(Decide c) {
        Locked locked = lock(c);
        HeldPaymentDecision rejected = locked.decision().rejected(personOf(c.checker().person()), c.reason(), locked.now());
        save(rejected);
        record(rejected, rejected.decidedBy(), OpsRole.CHECKER.name(), c.reason(), locked.now(), c.correlationId());
        return view(rejected, locked.now());
    }

    @Override
    public View get(String tenantId, String decisionId) {
        return view(store.find(tenantId, decisionId).orElseThrow(() -> notFound(decisionId)), store.now());
    }

    @Override
    public Paged<View> list(String tenantId, Status status, String paymentId, String cursor, int limit) {
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<HeldPaymentDecision> rows = store.list(tenantId, status, paymentId, after == null ? null : after.at(),
                after == null ? null : after.id(), limit + 1);
        boolean more = rows.size() > limit;
        List<HeldPaymentDecision> page = more ? rows.subList(0, limit) : rows;
        Instant now = store.now();
        return new Paged<>(page.stream().map(d -> view(d, now)).toList(),
                more ? OpsSupport.encode(page.getLast().proposedAt(), page.getLast().decisionId()) : null);
    }

    // ---- what the order tells us -------------------------------------------------------------------------------------

    @Override
    public void orderHeld(String tenantId, String paymentId, String correlationId) {
        lapseWaiting(tenantId, paymentId, correlationId); // left by a replica that did not know the decisions yet
        Instant now = store.now();
        store.saveHold(tenantId, paymentId, new Hold(now, now.plus(holdTime)));
    }

    @Override
    public void orderLeftHold(String tenantId, String paymentId, String correlationId) {
        lapseWaiting(tenantId, paymentId, correlationId);
    }

    private void lapseWaiting(String tenantId, String paymentId, String correlationId) {
        store.findWaitingForUpdate(tenantId, paymentId).ifPresent(d -> {
            Instant now = store.now();
            HeldPaymentDecision lapsed = d.lapsed(now);
            save(lapsed);
            record(lapsed, SYSTEM, "SYSTEM", null, now, correlationId);
        });
    }

    // ---- checks ------------------------------------------------------------------------------------------------------

    private record Locked(HeldPaymentDecision decision, Instant now) {
    }

    /** The waiting decision, locked after its order, once this person may decide it and there is time left. */
    private Locked lock(Decide c) {
        OpsActor checker = require(c.checker(), OpsRole.CHECKER);
        String paymentId = store.find(c.tenantId(), c.decisionId()).orElseThrow(() -> notFound(c.decisionId())).paymentId();
        PaymentOrderV2 order = orders.findForUpdate(c.tenantId(), paymentId).orElseThrow(() -> new OrderNotFound(paymentId));
        HeldPaymentDecision d = store.findForUpdate(c.tenantId(), c.decisionId()).orElseThrow(() -> notFound(c.decisionId()));
        if (d.version() != c.expectedVersion()) {
            throw new ControlVersionConflict("Expected decision version " + c.expectedVersion() + " but found " + d.version());
        }
        if (!d.isPending()) {
            throw ProblemException.conflict("HELD_PAYMENT_DECISION_STATE_CONFLICT", "Decision " + d.decisionId() + " is already " + d.status()
                    + ".");
        }
        if (d.proposedBy().id().equals(checker.id())) {
            throw new FourEyesViolation("The operator who proposed a decision on a held payment cannot decide it");
        }
        requireNotParty(c.checker(), order);
        requireState(order);
        Instant now = store.now(); // read after both locks, so time spent waiting for them counts
        requireTime(d.hold(), order.paymentId(), now);
        return new Locked(d, now);
    }

    private static OpsActor require(Operator operator, OpsRole role) {
        if (operator == null || operator.person() == null || !operator.person().has(role)) {
            throw new ProblemException(403, "FORBIDDEN", "Forbidden", "This step needs the " + role.name().toLowerCase(java.util.Locale.ROOT)
                    + " role.");
        }
        return operator.person();
    }

    private static void requireNotParty(Operator operator, PaymentOrderV2 order) {
        if (operator.linkedCustomerIds() == null) {
            throw new ProblemException(403, "FOUR_EYES_IDENTITY_UNKNOWN", "Four-eyes identity unknown",
                    "The operator's token does not say which customer identities the operator holds, so the decision is refused.");
        }
        if (operator.person().id().equals(order.partyId()) || operator.linkedCustomerIds().contains(order.partyId())) {
            throw new ProblemException(403, "OPERATOR_IS_PARTY", "Forbidden", "An operator cannot decide their own payment.");
        }
    }

    private Hold requireHeld(PaymentOrderV2 order, Instant now) {
        requireState(order);
        // A payment held before this release, or by a replica still on it, has no hold row: its last change was the hold.
        Hold hold = store.findHold(order.tenantId(), order.paymentId())
                .orElseGet(() -> new Hold(order.updatedAt(), order.updatedAt().plus(holdTime)));
        requireTime(hold, order.paymentId(), now);
        return hold;
    }

    private static void requireState(PaymentOrderV2 order) {
        if (order.status() != OrderStateV2.PENDING_REVIEW) {
            throw ProblemException.conflict("PAYMENT_NOT_HELD", "Payment " + order.paymentId() + " is not held for a check.");
        }
    }

    private static void requireTime(Hold hold, String paymentId, Instant now) {
        if (hold.endedAt(now)) {
            throw ProblemException.conflict("HELD_PAYMENT_TIME_ENDED", "The time to decide payment " + paymentId + " ended at " + hold.endsAt()
                    + ".");
        }
    }

    private void save(HeldPaymentDecision d) {
        if (!store.update(d)) {
            throw new ControlVersionConflict("Decision " + d.decisionId() + " changed concurrently");
        }
    }

    private void record(HeldPaymentDecision d, Person actor, String role, String detail, Instant now, String correlationId) {
        store.audit(d, actor, role, detail, now);
        events.changed(d, correlationId);
    }

    private static Person personOf(OpsActor a) {
        return new Person(a.id(), a.name());
    }

    private static View view(HeldPaymentDecision d, Instant now) {
        return new View(d, d.secondsLeft(now));
    }

    private static ProblemException notFound(String decisionId) {
        return ProblemException.notFound("HELD_PAYMENT_DECISION_NOT_FOUND", "No decision " + decisionId + ".");
    }
}
