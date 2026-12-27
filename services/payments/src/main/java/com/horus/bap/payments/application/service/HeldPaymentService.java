package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.payments.application.port.in.HeldPaymentTimes;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OrderV2UseCase.Transition;
import com.horus.bap.payments.application.port.in.Paged;
import com.horus.bap.payments.application.port.out.HeldPaymentDecisionStore;
import com.horus.bap.payments.application.port.out.HeldPaymentDecisionStore.NameCheck;
import com.horus.bap.payments.application.port.out.HeldPaymentStore;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Outcome;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Person;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import com.horus.bap.payments.domain.model.HoldTime;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.OpsRole;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Two people decide a payment held for a check: one proposes, a different one approves, and the payment moves in the transaction of the
 * approval (D-148, D-149).
 *
 * <p>Every command locks the order row first and the decision second. A move of the order from elsewhere takes the same order row and then
 * lapses the waiting proposal through {@link HeldPaymentTimesService}, so of an approval and an expiry that arrive together exactly one takes effect.
 */
public class HeldPaymentService implements HeldPaymentUseCase {

    /** What a refused order shows. The operators' reason is never put on the order, because the order is read by the customer channel. */
    private static final String REFUSED = "PAYMENT_BLOCKED";
    private static final Person UNKNOWN = new Person("unknown", "unknown");
    private static final Logger LOG = LoggerFactory.getLogger(HeldPaymentService.class);

    private final HeldPaymentDecisionStore store;
    private final HeldPaymentStore holds;
    private final HeldPaymentTimes times;
    private final HeldPaymentSteps steps;
    private final OrderV2Store orders;
    private final OrderV2UseCase transitions;
    private final OrderV2Policy policy;

    public HeldPaymentService(HeldPaymentDecisionStore store, HeldPaymentStore holds, HeldPaymentTimes times, HeldPaymentSteps steps,
                              OrderV2Store orders, OrderV2UseCase transitions, OrderV2Policy policy) {
        this.policy = policy;
        this.store = store;
        this.holds = holds;
        this.times = times;
        this.steps = steps;
        this.orders = orders;
        this.transitions = transitions;
    }

    @Override
    public void requireRole(String tenantId, Step step, String id, Operator operator) {
        OpsRole role = step == Step.PROPOSE ? OpsRole.MAKER : OpsRole.CHECKER;
        if (operator != null && operator.person() != null && operator.person().has(role)) {
            return;
        }
        // The body the API answers for every refused token, so a wrong role reads the same with or without a record.
        ProblemException refusal = new ProblemException(403, "FORBIDDEN", "Forbidden", "The token does not allow this operation.");
        Attempt attempt = id == null ? null : attempt(tenantId, step, id, operator);
        if (attempt == null) {
            LOG.warn("tenant {}: a {} by {} on an unknown payment or decision was refused, the {} role is missing", tenantId, step,
                    operator == null || operator.person() == null ? UNKNOWN.id() : operator.person().id(), role);
            throw refusal;
        }
        throw refused(attempt, "FORBIDDEN", refusal);
    }

    /** What a refused attempt was about; null when the bank has no such payment or decision. */
    private Attempt attempt(String tenantId, Step step, String id, Operator operator) {
        if (step == Step.PROPOSE) {
            return orders.find(tenantId, id).map(o -> new Attempt(tenantId, id, null, null, operator, step.name())).orElse(null);
        }
        return store.find(tenantId, id).map(d -> new Attempt(tenantId, d.paymentId(), id, d.outcome(), operator, step.name())).orElse(null);
    }

    @Override
    public View propose(Propose c) {
        Attempt attempt = new Attempt(c.tenantId(), c.paymentId(), null, c.outcome(), c.maker(), Step.PROPOSE.name());
        requireRole(c.tenantId(), Step.PROPOSE, c.paymentId(), c.maker());
        OpsActor maker = c.maker().person();
        PaymentOrderV2 order = orders.findForUpdate(c.tenantId(), c.paymentId())
                .orElseThrow(() -> new OrderNotFound(c.paymentId()));
        requireNotParty(attempt, order);
        Instant now = holds.now();
        HoldTime hold = requireHeld(order, now, c.outcome());
        HeldPaymentDecision proposed = HeldPaymentDecision.propose(c.tenantId(), Ulid.prefixed("hpd"), c.paymentId(), c.outcome(), c.reason(),
                personOf(maker), c.maker().linkedCustomerIds(), hold, now);
        if (!store.insert(proposed)) {
            throw ProblemException.conflict("HELD_PAYMENT_DECISION_WAITING", "A proposal for payment " + c.paymentId()
                    + " already waits for a second person.");
        }
        steps.record(proposed, proposed.proposedBy(), OpsRole.MAKER.name(), c.reason(), now, c.correlationId());
        return view(proposed, now);
    }

    @Override
    public View approve(Decide c) {
        Locked locked = lock(c, Step.APPROVE);
        Instant now = locked.now();
        if (locked.decision().outcome() == Outcome.RELEASE && !holds.waitsForDecision(c.tenantId(), locked.decision().paymentId())) {
            throw releaseNotAllowed(locked.decision().paymentId());
        }
        HeldPaymentDecision approved = locked.decision().approved(personOf(c.checker().person()), now);
        steps.save(approved);
        steps.record(approved, approved.decidedBy(), OpsRole.CHECKER.name(), approved.reason(), now, c.correlationId());
        // The decision is stored as APPROVED before the order moves, so the hook below finds no waiting proposal to lapse.
        Transition move = approved.outcome() == Outcome.RELEASE ? Transition.of(OrderV2UseCase.Step.CLEAR_REVIEW)
                : new Transition(OrderV2UseCase.Step.REFUSE_HELD, REFUSED, null, null);
        transitions.transition(c.tenantId(), approved.paymentId(), move, c.correlationId());
        return view(approved, now);
    }

    @Override
    public View reject(Decide c) {
        Locked locked = lock(c, Step.REJECT);
        HeldPaymentDecision rejected = locked.decision().rejected(personOf(c.checker().person()), c.reason(), locked.now());
        steps.save(rejected);
        steps.record(rejected, rejected.decidedBy(), OpsRole.CHECKER.name(), c.reason(), locked.now(), c.correlationId());
        return view(rejected, locked.now());
    }

    @Override
    public View get(String tenantId, String decisionId) {
        return view(store.find(tenantId, decisionId).orElseThrow(() -> notFound(decisionId)), holds.now());
    }

    @Override
    public Paged<View> list(String tenantId, Status status, String paymentId, String cursor, int limit) {
        OpsSupport.Position after = OpsSupport.decode(cursor);
        List<HeldPaymentDecision> rows = store.list(tenantId, status, paymentId, after == null ? null : after.at(),
                after == null ? null : after.id(), limit + 1);
        boolean more = rows.size() > limit;
        List<HeldPaymentDecision> page = more ? rows.subList(0, limit) : rows;
        Instant now = holds.now();
        Map<String, NameCheck> nameChecks = store.nameChecks(tenantId,
                page.stream().filter(HeldPaymentDecision::isPending).map(HeldPaymentDecision::paymentId).toList());
        return new Paged<>(page.stream().map(d -> view(d, now, nameChecks)).toList(),
                more ? OpsSupport.encode(page.getLast().proposedAt(), page.getLast().decisionId()) : null);
    }

    @Override
    public void refuseOldRelease(String tenantId, String paymentId, String subject) {
        if (orders.find(tenantId, paymentId).isEmpty()) {
            throw ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found.");
        }
        LOG.warn("payment {}: :clear-review refused, a held payment is released only by a decision of two people", paymentId);
        Person caller = subject == null || subject.isBlank() ? UNKNOWN : new Person(subject, subject);
        store.refused(tenantId, paymentId, null, Outcome.RELEASE.name(), caller, "SERVICE", "CLEAR_REVIEW", "PAYMENT_STATE_CONFLICT");
        throw ProblemException.conflict("PAYMENT_STATE_CONFLICT",
                "A held payment is released only through /api/v1/held-payment-decisions; nothing was changed.");
    }

    // ---- checks ------------------------------------------------------------------------------------------------------

    private record Locked(HeldPaymentDecision decision, Instant now) {
    }

    /** One command of one person, for the record of a refusal. {@code decisionId} and {@code outcome} may be null. */
    private record Attempt(String tenantId, String paymentId, String decisionId, Outcome outcome, Operator operator, String step) {
    }

    /** The waiting decision, locked after its order, once this person may decide it and there is time left. */
    private Locked lock(Decide c, Step step) {
        requireRole(c.tenantId(), step, c.decisionId(), c.checker());
        HeldPaymentDecision found = store.find(c.tenantId(), c.decisionId()).orElseThrow(() -> notFound(c.decisionId()));
        String paymentId = found.paymentId();
        Attempt attempt = new Attempt(c.tenantId(), paymentId, c.decisionId(), found.outcome(), c.checker(), step.name());
        OpsActor checker = c.checker().person();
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
            throw refused(attempt, "FOUR_EYES_REQUIRED",
                    new FourEyesViolation("The operator who proposed a decision on a held payment cannot decide it"));
        }
        if (d.sharesACustomerWith(c.checker().linkedCustomerIds())) {
            throw refused(attempt, "FOUR_EYES_REQUIRED",
                    new FourEyesViolation("The operator holds a customer identity the proposer also holds, so they are not a second person"));
        }
        requireNotParty(attempt, order);
        requireState(order);
        Instant now = holds.now(); // read after both locks, so time spent waiting for them counts
        // The stored end, the one the end of an undecided hold is checked against too.
        requireTime(times.holdOf(order.tenantId(), order.paymentId(), order.updatedAt()), order.paymentId(), now);
        return new Locked(d, now);
    }

    private void requireNotParty(Attempt a, PaymentOrderV2 order) {
        Operator operator = a.operator();
        if (operator.linkedCustomerIds() == null) {
            throw refused(a, "FOUR_EYES_IDENTITY_UNKNOWN", new ProblemException(403, "FOUR_EYES_IDENTITY_UNKNOWN", "Four-eyes identity unknown",
                    "The operator's token does not say which customer identities the operator holds, so the decision is refused."));
        }
        if (operator.person().id().equals(order.partyId()) || operator.linkedCustomerIds().contains(order.partyId())) {
            throw refused(a, "OPERATOR_IS_PARTY",
                    new ProblemException(403, "OPERATOR_IS_PARTY", "Forbidden", "An operator cannot decide their own payment."));
        }
    }

    /** A refusal that must be recorded, on its way out of the command. Only {@link #recordingRefusals} may catch it. */
    private static final class RefusedAttempt extends RuntimeException {
        private final transient Attempt attempt;
        private final String code;
        private final transient RuntimeException refusal;

        RefusedAttempt(Attempt attempt, String code, RuntimeException refusal) {
            super(refusal);
            this.attempt = attempt;
            this.code = code;
            this.refusal = refusal;
        }
    }

    private static RuntimeException refused(Attempt a, String code, RuntimeException refusal) {
        return new RefusedAttempt(a, code, refusal);
    }

    @Override
    public <T> T recordingRefusals(Supplier<T> command) {
        try {
            return command.get();
        } catch (RefusedAttempt r) {
            record(r);
            throw r.refusal;
        }
    }

    /** One row, before the caller gets the refusal. A failure to record is logged and does not hide the refusal. */
    private void record(RefusedAttempt r) {
        Attempt a = r.attempt;
        OpsActor who = a.operator() == null ? null : a.operator().person();
        try {
            store.refused(a.tenantId(), a.paymentId(), a.decisionId(), a.outcome() == null ? null : a.outcome().name(),
                    who == null ? UNKNOWN : personOf(who), who == null ? "NONE" : who.roleName(), a.step(), r.code);
        } catch (RuntimeException e) {
            // Then this line is the only trace of the attempt.
            LOG.error("tenant {}, payment {}: could not record a refused {} by {} ({})", a.tenantId(), a.paymentId(), a.step(),
                    who == null ? UNKNOWN.id() : who.id(), r.code, e);
        }
    }

    private HoldTime requireHeld(PaymentOrderV2 order, Instant now, Outcome outcome) {
        requireState(order);
        if (outcome == Outcome.RELEASE && !holds.waitsForDecision(order.tenantId(), order.paymentId())) {
            // No process waits to send the payment on: letting it go would change the order and nothing else. It can only be refused.
            throw releaseNotAllowed(order.paymentId());
        }
        HoldTime hold = times.holdOf(order.tenantId(), order.paymentId(), order.updatedAt());
        requireTime(hold, order.paymentId(), now);
        return hold;
    }

    private static ProblemException releaseNotAllowed(String paymentId) {
        return ProblemException.conflict("HELD_PAYMENT_RELEASE_NOT_ALLOWED", "Payment " + paymentId
                + " has no process that waits for the decision and would send it on. It can only be refused.");
    }

    private static void requireState(PaymentOrderV2 order) {
        if (order.status() != OrderStateV2.PENDING_REVIEW) {
            throw ProblemException.conflict("PAYMENT_NOT_HELD", "Payment " + order.paymentId() + " is not held for a check.");
        }
    }

    private static void requireTime(HoldTime hold, String paymentId, Instant now) {
        if (hold.endedAt(now)) {
            throw ProblemException.conflict("HELD_PAYMENT_TIME_ENDED", "The time to decide payment " + paymentId + " ended at " + hold.endsAt()
                    + ".");
        }
    }

    private static Person personOf(OpsActor a) {
        return new Person(a.id(), a.name());
    }

    private View view(HeldPaymentDecision d, Instant now) {
        return view(d, now, d.isPending() ? store.nameChecks(d.tenantId(), List.of(d.paymentId())) : Map.of());
    }

    private View view(HeldPaymentDecision d, Instant now, Map<String, NameCheck> nameChecks) {
        NameCheck check = d.isPending() ? nameChecks.get(d.paymentId()) : null;
        return new View(d, d.secondsLeft(now), check == null ? null : nameCheckEnded(check, now));
    }

    /** True only when a release would be refused: a check that is renewed after the release (#701) has no end here. */
    private boolean nameCheckEnded(NameCheck c, Instant now) {
        boolean renewed = NameCheckRenewal.couldRenew(policy, c.paymentType(), c.creditorKind(), c.partyId(), c.lookup()) && c.lookup().comparable();
        return !renewed && !now.isBefore(c.lookup().expiresAt());
    }

    private static ProblemException notFound(String decisionId) {
        return ProblemException.notFound("HELD_PAYMENT_DECISION_NOT_FOUND", "No decision " + decisionId + ".");
    }
}
