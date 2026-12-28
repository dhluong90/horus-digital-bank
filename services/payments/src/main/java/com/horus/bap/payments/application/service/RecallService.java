package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.HubRecalls;
import com.horus.bap.payments.application.port.out.M4Events;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.RecallStore;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.EvidenceText;
import com.horus.bap.payments.domain.model.Recall;
import com.horus.bap.payments.domain.model.Recall.Status;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HexFormat;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Recall cases (#319, D-113). FAST and PayNow are irrevocable, so a recall is a request the receiving bank must agree to. The case
 * starts when the customer asks, waits for an operator (four eyes, never the same identity), goes to the hub once, and ends with the
 * hub's answer; an accepted recall arrives later as a return, which the order applies (#320). The hub is called outside any
 * transaction with the case id as key, so a repeat after a lost answer cannot ask twice.
 */
public class RecallService implements RecallUseCase {

    private static final Logger LOG = LoggerFactory.getLogger(RecallService.class);

    /** The longest additional information the hub takes on a recall (camt.056). */
    private static final int HUB_INFO_LIMIT = 105;

    private final RecallStore store;
    private final OrderV2Store orders;
    private final MaskedPayees payees;
    private final HubRecalls hub;
    private final M4Events events;
    private final Transactions tx;
    private final Clock clock;
    private final M4Properties.Recall props;
    private final M4Properties.RecallSend retry;
    private final AlertService alerts;
    private final StepUpRule stepUpRule;
    private final CustomerStepUp stepUp;
    private final ZoneId zone;
    /** Counts a step-up token spent by a request that then lost the cap race: counter {@code recall.stepup.burned_on_cap_race}. */
    private final Runnable burnedOnCapRace;

    public RecallService(RecallStore store, OrderV2Store orders, MaskedPayees payees, HubRecalls hub, M4Events events, Transactions tx, Clock clock,
                         M4Properties.Recall props, M4Properties.RecallSend retry, AlertService alerts, StepUpRule stepUpRule,
                         CustomerStepUp stepUp, ZoneId zone, Runnable burnedOnCapRace) {
        this.burnedOnCapRace = burnedOnCapRace;
        this.alerts = alerts;
        this.stepUpRule = stepUpRule;
        this.stepUp = stepUp;
        this.zone = zone;
        this.store = store;
        this.orders = orders;
        this.payees = payees;
        this.hub = hub;
        this.events = events;
        this.tx = tx;
        this.clock = clock;
        this.props = props;
        this.retry = retry;
    }

    @Override
    public Recall request(Request r) {
        String iso = props.reasons().get(r.reason());
        if (iso == null) {
            throw ProblemException.validation("reason", "must be one of " + props.reasons().keySet().stream().sorted().toList());
        }
        String evidence = EvidenceText.clean(r.evidence(), props.maxEvidence());
        String recallId = "rcl_" + digest(r.tenantId(), r.partyId(), r.key()).substring(0, 32);
        Optional<Recall> same = store.find(r.tenantId(), recallId);
        if (same.isPresent()) {
            if (!same.get().paymentId().equals(r.paymentId()) || !same.get().partyId().equals(r.partyId())) {
                throw ProblemException.unprocessable("IDEMPOTENCY_KEY_REUSE_MISMATCH", "Idempotency key reused",
                        "This key was used for another recall request.");
            }
            return same.get();
        }
        if (!props.enabled()) {
            throw ProblemException.unprocessable("RECALL_NOT_ALLOWED", "Recall not allowed", "This payment cannot be recalled.");
        }
        // Ownership and tenancy: the order is read by the tenant of the token and must belong to the customer; anything else is a 404.
        PaymentOrderV2 order = orders.find(r.tenantId(), r.paymentId()).filter(o -> o.partyId().equals(r.partyId()))
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + r.paymentId() + " not found."));
        Instant now = clock.instant();
        // A payment with an open case answers with that case: no second case, no step-up spent, no second alert.
        Optional<Recall> open = store.latestForPayment(r.tenantId(), r.paymentId()).filter(c -> c.status().open());
        if (open.isPresent()) {
            return open.get();
        }
        checkAllowed(order, now);
        checkCap(r.tenantId(), r.partyId(), now, false);
        CustomerStepUp.Consumed proof = null;
        if (stepUpRule.required(r.tenantId(), r.partyId(), order.paymentType(), order.amount(), r.deviceId())) {
            // Spent before the transaction on purpose: no HTTP inside a DB transaction. Losing the cap race burns the token; the customer re-does step-up.
            proof = spend(r, order);
        }
        CustomerStepUp.Consumed used = proof;
        Recall row = new Recall(r.tenantId(), recallId, r.paymentId(), r.partyId(), r.reason(), iso, evidence, Status.REQUESTED,
                r.partyId(), null, null, null, "RCL-" + recallId.substring(4, 16).toUpperCase(), null, now, null, null, null);
        return tx.inTransaction(() -> {
            // The lock and the count come before the insert, in this transaction: two requests of one customer run one after the other.
            try {
                checkCap(r.tenantId(), r.partyId(), now, true);
            } catch (ProblemException e) {
                if (used == null) {
                    throw e;
                }
                burnedOnCapRace.run();
                LOG.info("recall of {} refused at the locked cap check after step-up {} was spent", r.paymentId(), used.authorisationRef());
                throw ProblemException.unprocessable("RECALL_DAILY_LIMIT_REACHED", "Daily limit reached",
                        props.blockedWording().getOrDefault("RECALL_DAILY_LIMIT_REACHED", "Try again tomorrow.")
                                + " Your confirmation was used by this attempt; confirm again before you retry.");
            }
            if (used != null && !store.useStepUp(r.tenantId(), used.authorisationRef(), r.paymentId(), now)) {
                LOG.warn("recall of {} refused: step-up {} was already used", r.paymentId(), used.authorisationRef());
                throw stepUpInvalid();
            }
            if (!store.insert(row)) {
                // Either a concurrent request with the same key (the same case) or another case of the payment that is still open.
                Optional<Recall> existing = store.find(r.tenantId(), recallId);
                if (existing.isPresent()) {
                    return existing.get();
                }
                Optional<Recall> other = store.latestForPayment(r.tenantId(), r.paymentId()).filter(c -> c.status().open());
                if (other.isPresent()) {
                    return other.get();
                }
                throw ProblemException.conflict("RECALL_ALREADY_OPEN", "A recall of this payment is already open.");
            }
            store.audit(r.tenantId(), recallId, "REQUESTED", r.partyId(),
                    "reason=" + r.reason() + (used == null ? "; step-up not required" : "; step-up " + used.authorisationRef()), now);
            events.recall("requested", row, r.correlationId());
            String hubRef = order.submission() == null ? null : order.submission().hubReference();
            alerts.recallRequested(r.tenantId(), r.partyId(), recallId, r.paymentId(), order.debtorAccountId(), order.amount(),
                    hubRef, now, r.correlationId());
            return row;
        });
    }

    /** D-139: at most {@code maxPerDay} requests a customer opens in one business-zone day; a closed case still counts. */
    private void checkCap(String tenantId, String partyId, Instant now, boolean lock) {
        LocalDate today = now.atZone(zone).toLocalDate();
        Instant from = today.atStartOfDay(zone).toInstant();
        Instant to = today.plusDays(1).atStartOfDay(zone).toInstant();
        int opened = lock ? store.lockAndCountOpened(tenantId, partyId, from, to) : store.countOpened(tenantId, partyId, from, to);
        if (opened >= props.maxPerDay()) {
            throw ProblemException.unprocessable("RECALL_DAILY_LIMIT_REACHED", "Daily limit reached",
                    props.blockedWording().getOrDefault("RECALL_DAILY_LIMIT_REACHED", "Try again tomorrow."));
        }
    }

    /** Spends the customer's token at iam for this payment only; the binding is rebuilt here from the stored order. */
    private CustomerStepUp.Consumed spend(Request r, PaymentOrderV2 order) {
        if (r.stepUpToken() == null || r.stepUpToken().isBlank()) {
            throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Step-up required", "Confirm it's you first, then repeat the request.");
        }
        Map<String, String> binding = new LinkedHashMap<>();
        binding.put("paymentId", order.paymentId());
        binding.put("currency", order.amount().currency().getCurrencyCode());
        binding.put("amountMinor", Long.toString(order.amount().minorUnits()));
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(r.tenantId(), r.partyId(), "pay-recall-" + digest(r.tenantId(), r.partyId(), order.paymentId(), r.key()),
                    r.stepUpToken(), props.stepUpAction(), binding);
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("recall of {} not requested: iam step-up unavailable ({})", order.paymentId(), e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The step-up could not be checked; nothing was requested. Repeat the call with the same key.");
        }
        return switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused refused -> {
                LOG.info("recall of {} not requested: iam refused the step-up ({})", order.paymentId(), refused.code());
                throw stepUpInvalid();
            }
        };
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The customer's step-up does not approve asking for this payment back. Ask the customer to confirm again.");
    }

    @Override
    public Assessment assess(String tenantId, String partyId, String paymentId, String deviceId) {
        PaymentOrderV2 order = orders.find(tenantId, paymentId).filter(o -> o.partyId().equals(partyId))
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found."));
        Instant now = clock.instant();
        String code = null;
        if (!props.enabled()) {
            code = "RECALL_NOT_ALLOWED";
        } else if (store.latestForPayment(tenantId, paymentId).filter(c -> c.status().open()).isPresent()) {
            code = "RECALL_ALREADY_OPEN";
        } else {
            try {
                checkAllowed(order, now);
                checkCap(tenantId, partyId, now, false);
            } catch (ProblemException e) {
                code = e.code();
            }
        }
        if (code != null) {
            return new Assessment(false, code, props.blockedWording().getOrDefault(code, props.blockedWording().get("RECALL_NOT_ALLOWED")), false);
        }
        return new Assessment(true, null, null, stepUpRule.required(tenantId, partyId, order.paymentType(), order.amount(), deviceId));
    }

    @Override
    public ReasonList reasons() {
        List<Reason> list = new ArrayList<>();
        props.reasonLabels().forEach((code, label) -> {
            if (props.reasons().containsKey(code)) {
                list.add(new Reason(code, label));
            }
        });
        props.reasons().keySet().stream().sorted().filter(c -> !props.reasonLabels().containsKey(c)).forEach(c -> list.add(new Reason(c, c)));
        return new ReasonList(List.copyOf(list), props.maxEvidence(), props.windowDays());
    }

    /** D-113: settled, sent by the customer, inside the window, of a payment type and creditor kind that may be recalled. */
    private void checkAllowed(PaymentOrderV2 o, Instant now) {
        String kind = props.allowedKinds().get(o.paymentType());
        if (o.status() != OrderStateV2.SETTLED || kind == null || !kind.equals(o.creditorKind())) {
            throw ProblemException.unprocessable("RECALL_NOT_ALLOWED", "Recall not allowed", "This payment cannot be recalled.");
        }
        Instant settled = o.settledAt() != null ? o.settledAt() : o.updatedAt();
        if (settled == null || Duration.between(settled, now).compareTo(Duration.ofDays(props.windowDays())) > 0) {
            throw ProblemException.unprocessable("RECALL_WINDOW_PASSED", "Recall window passed",
                    "A recall can be asked for within " + props.windowDays() + " days of the payment.");
        }
    }

    @Override
    public Recall get(String tenantId, String partyId, String recallId) {
        return store.find(tenantId, recallId).filter(c -> c.partyId().equals(partyId)).orElseThrow(() -> notFound(recallId));
    }

    @Override
    public Optional<Recall> latestForPayment(String tenantId, String partyId, String paymentId) {
        return store.latestForPayment(tenantId, paymentId).filter(c -> c.partyId().equals(partyId));
    }

    @Override
    public Optional<PaymentFacts> paymentOf(Recall c) {
        return Optional.ofNullable(paymentsOf(c.tenantId(), java.util.List.of(c)).get(c.paymentId()));
    }

    @Override
    public java.util.Map<String, PaymentFacts> paymentsOf(String tenantId, java.util.List<Recall> recalls) {
        java.util.List<String> ids = recalls.stream().map(Recall::paymentId).distinct().toList();
        java.util.Map<String, String> names = payees.of(tenantId, ids);
        return orders.findAll(tenantId, ids).stream()
                .collect(java.util.stream.Collectors.toMap(PaymentOrderV2::paymentId, o -> factsOf(o, names.get(o.paymentId()))));
    }

    /** Read when it is shown, so a case stored earlier gets the name too. */
    private static PaymentFacts factsOf(PaymentOrderV2 o, String payeeName) {
        return new PaymentFacts(o.amount(), payeeName, o.paymentType(), o.settledAt() != null ? o.settledAt() : o.createdAt());
    }

    @Override
    public java.util.List<Recall> list(String tenantId, Status status, int limit) {
        return store.listByStatus(tenantId, status, Math.max(1, Math.min(limit, 200)));
    }

    @Override
    public Recall read(String tenantId, String recallId) {
        return store.find(tenantId, recallId).orElseThrow(() -> notFound(recallId));
    }

    @Override
    public Recall approve(String tenantId, String recallId, Operator operator, String note, String correlationId) {
        Recall decided = decide(tenantId, recallId, operator, Status.APPROVED, note, "APPROVED", "approved", correlationId);
        return decided.status() == Status.APPROVED ? send(tenantId, recallId, correlationId) : decided;
    }

    @Override
    public Recall reject(String tenantId, String recallId, Operator operator, String reason, String correlationId) {
        if (reason == null || reason.isBlank()) {
            throw ProblemException.validation("reason", "is required");
        }
        return decide(tenantId, recallId, operator, Status.REJECTED, reason.strip(), "REJECTED", "rejected", correlationId);
    }

    private Recall decide(String tenantId, String recallId, Operator operator, Status to, String why, String action, String eventType,
                          String correlationId) {
        String operatorId = operator == null ? null : operator.id();
        return tx.inTransaction(() -> {
            Recall c = store.findForUpdate(tenantId, recallId).orElseThrow(() -> notFound(recallId));
            if (operatorId != null && c.status() == to && operatorId.equals(c.checkerId())) {
                return c; // a replay of the same decision by the same operator
            }
            if (operatorId == null || operatorId.isBlank()) {
                throw fourEyes();
            }
            Set<String> linked = operator.linkedCustomerIds();
            if (linked == null) {
                // The token does not say whether the operator is also a customer, so four eyes cannot be shown: refuse.
                throw new ProblemException(403, "FOUR_EYES_IDENTITY_UNKNOWN", "Four-eyes identity unknown",
                        "The operator's token does not say which customer identities the operator holds, so the decision is refused.");
            }
            if (operatorId.equals(c.makerId()) || linked.contains(c.makerId()) || linked.contains(c.partyId())) {
                throw fourEyes();
            }
            if (c.status() != Status.REQUESTED) {
                throw ProblemException.conflict("RECALL_STATE_CONFLICT", "Recall " + recallId + " is " + c.status() + "; it was already decided.");
            }
            Instant now = clock.instant();
            Recall next = c.decided(to, operatorId, why, now);
            store.update(next);
            store.audit(tenantId, recallId, action, operatorId, why == null ? null : "note recorded", now);
            events.recall(eventType, next, correlationId);
            if (to == Status.REJECTED) {
                tellRefused(next, now, correlationId);
            }
            return next;
        });
    }

    @Override
    public Recall send(String tenantId, String recallId, String correlationId) {
        return trySend(tenantId, recallId, correlationId).recall();
    }

    @Override
    public SendResult trySend(String tenantId, String recallId, String correlationId) {
        Recall c = read(tenantId, recallId);
        if (c.status() != Status.APPROVED) {
            return new SendResult(c, false);
        }
        PaymentOrderV2 order = orders.find(tenantId, c.paymentId()).orElseThrow(() -> notFound(recallId));
        String info = EvidenceText.cut(c.evidence(), HUB_INFO_LIMIT);
        HubRecalls.Outcome out = hub.request(tenantId, new HubRecalls.Request(order.endToEndId(), recallId, c.isoReason(),
                c.caseReference(), info));
        boolean noAnswer = out instanceof HubRecalls.NoAnswer;
        Recall after = tx.inTransaction(() -> {
            Recall cur = store.findForUpdate(tenantId, recallId).orElseThrow(() -> notFound(recallId));
            if (cur.status() != Status.APPROVED) {
                return cur;
            }
            Instant now = clock.instant();
            switch (out) {
                case HubRecalls.Sent s -> {
                    Recall sent = cur.sent(s.hubRecallId(), now);
                    store.update(sent);
                    store.audit(tenantId, recallId, "SENT", "payments-svc", "hub recall id " + s.hubRecallId(), now);
                    events.recall("sent", sent, correlationId);
                    return sent;
                }
                case HubRecalls.Refused r -> {
                    Recall done = cur.answered(false, r.code(), now);
                    store.update(done);
                    store.audit(tenantId, recallId, "REFUSED_BY_HUB", "payments-svc", r.code(), now);
                    events.recall("refused", done, correlationId);
                    tellRefused(done, now, correlationId);
                    return done;
                }
                case HubRecalls.Unavailable u -> {
                    return failed(cur, u.detail(), now, correlationId);
                }
                case HubRecalls.NoAnswer u -> {
                    return failed(cur, u.detail(), now, correlationId);
                }
            }
        });
        return new SendResult(after, noAnswer);
    }

    /** The hub did not take it. Waits longer after each failure; once the case is {@code maxAge} old it is stalled and an operator is told. */
    private Recall failed(Recall cur, String detail, Instant now, String correlationId) {
        int failures = store.recordSendFailure(cur.tenantId(), cur.recallId());
        Instant approved = cur.decidedAt() != null ? cur.decidedAt() : cur.requestedAt();
        if (Duration.between(approved, now).compareTo(retry.maxAge()) >= 0) {
            if (store.markSendStalled(cur.tenantId(), cur.recallId(), now)) {
                store.audit(cur.tenantId(), cur.recallId(), "SEND_STALLED", "payments-svc", failures + " failed sends in " + retry.maxAge(), now);
                events.recall("stuck", cur, correlationId);
                LOG.error("recall {} is approved but the hub did not take it in {} ({} attempts): {}", cur.recallId(), retry.maxAge(),
                        failures, detail);
            }
        } else {
            store.scheduleNextSend(cur.tenantId(), cur.recallId(), now.plus(retry.backoff(failures)));
            LOG.warn("recall {} stays approved, the hub could not take it (attempt {}): {}", cur.recallId(), failures, detail);
        }
        return cur;
    }

    @Override
    public boolean onHubAnswer(String tenantId, String eventId, String paymentId, String hubRecallId, boolean accepted, String reasonCode,
                               Instant answeredAt, String correlationId) {
        return tx.inTransaction(() -> {
            if (!store.firstSeenHubEvent(tenantId, eventId, "payment-hub.recall.answered.v1", paymentId)) {
                return false;
            }
            // An answer that names a hub recall id is applied to that case only. The payment is the fallback when the hub gave no id;
            // an id that matches no case is refused, never guessed onto another case of the payment.
            Optional<Recall> found = hubRecallId == null ? store.sentForPayment(tenantId, paymentId)
                    : store.findByHubRecallId(tenantId, hubRecallId);
            if (found.isEmpty()) {
                LOG.warn("recall answer {} matches no sent case of payment {}", eventId, paymentId);
                return false;
            }
            Recall c = store.findForUpdate(tenantId, found.get().recallId()).orElseThrow();
            if (!c.paymentId().equals(paymentId) || c.status() != Status.SENT) {
                return false;
            }
            Instant now = answeredAt != null ? answeredAt : clock.instant();
            Recall done = c.answered(accepted, accepted ? null : reasonCode == null ? "RECALL_REFUSED" : reasonCode, now);
            store.update(done);
            store.audit(tenantId, c.recallId(), accepted ? "ACCEPTED_BY_HUB" : "REFUSED_BY_HUB", "payment-hub", reasonCode, now);
            events.recall(accepted ? "accepted" : "refused", done, correlationId);
            if (!accepted) {
                tellRefused(done, clock.instant(), correlationId);
            }
            return true;
        });
    }

    /** An accepted request needs no alert here: the money coming back raises its own. */
    private void tellRefused(Recall c, Instant now, String correlationId) {
        orders.find(c.tenantId(), c.paymentId()).ifPresent(order -> alerts.recallRefused(c.tenantId(), c.partyId(), c.recallId(), c.paymentId(),
                order.debtorAccountId(), order.amount(), now, correlationId));
    }

    private static ProblemException fourEyes() {
        return ProblemException.unprocessable("FOUR_EYES_REQUIRED", "Four-eyes approval required",
                "The operator must be a different identity from the customer who asked.");
    }

    private static ProblemException notFound(String recallId) {
        return ProblemException.notFound("RECALL_NOT_FOUND", "Recall " + recallId + " not found.");
    }

    private static String digest(String... parts) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(String.join("|", parts).getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
