package com.horus.bap.payments.application.service;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.StatusAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.SubmitOutcome;
import com.horus.bap.payments.application.port.out.PaymentHub.Unavailable;
import com.horus.bap.payments.application.port.out.PaymentHub.Unconfirmed;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2.Change;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2.IllegalTransition;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.SubmissionV2;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Payment Order v2 on the ADR-0008 state machine. Calls to the hub and the core run outside any transaction; each state
 * change and its events commit together (outbox). Channel transitions run in the caller's transaction (the idempotent
 * executor's); the hub operations open their own.
 */
public class OrderV2Service implements OrderV2UseCase {

    private static final Logger LOG = LoggerFactory.getLogger(OrderV2Service.class);
    private static final Set<OrderStateV2> NOT_COUNTED = Set.of(OrderStateV2.REJECTED, OrderStateV2.BLOCKED, OrderStateV2.EXPIRED,
            OrderStateV2.FAILED, OrderStateV2.RETURNED);
    private static final Set<OrderStateV2> RELEASE_LIMIT = Set.of(OrderStateV2.FAILED, OrderStateV2.REJECTED, OrderStateV2.EXPIRED);
    /** The last compensation step of a FAILED, REJECTED or EXPIRED order finished (#286). */
    static final String COMPENSATED = "payments.order.compensated.v2";
    private static final Set<String> CREDITOR_KINDS = Set.of("ACCOUNT", "PROXY", "BILLER", "OVERSEAS");

    private final OrderV2Store store;
    private final EventPublisher events;
    private final PaymentHub hub;
    private final CoreHolds holds;
    private final OrderLimits limits;
    private final Transactions tx;
    private final OrderV2Policy policy;
    private final Clock clock;
    private final ZoneId businessZone;
    private final ProxyLookupUseCase lookups;

    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, null);
    }

    /** @param lookups the proxy lookups a PROXY creditor routes by (#292); null where no PROXY order is made */
    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, ProxyLookupUseCase lookups) {
        this.lookups = lookups;
        this.store = store;
        this.events = events;
        this.hub = hub;
        this.holds = holds;
        this.limits = limits;
        this.tx = tx;
        this.policy = policy;
        this.clock = clock;
        this.businessZone = businessZone;
    }

    // ---- create and read --------------------------------------------------------------------------------------------

    @Override
    public View create(Create c) {
        if (policy.serviceLevel(c.paymentType()).isEmpty()) {
            throw ProblemException.unprocessable("PAYMENT_TYPE_UNKNOWN", "Unknown payment type",
                    "Payment type " + c.paymentType() + " is not in the bank profile.");
        }
        if (policy.inactiveTypes().contains(c.paymentType())) {
            throw ProblemException.unprocessable("PAYMENT_TYPE_INACTIVE", "Payment type switched off",
                    "Payment type " + c.paymentType() + " is not active.");
        }
        Object kind = c.creditor() == null ? null : c.creditor().get("kind");
        if (kind == null || !CREDITOR_KINDS.contains(kind.toString())) {
            throw ProblemException.validation("creditor.kind", "must be one of " + CREDITOR_KINDS);
        }
        if (policy.nameCheckRequired(c.paymentType()) && !"PROXY".equals(kind)) {
            throw new NameCheckRequired(); // a type that needs a name check pays only a PROXY creditor backed by a lookup
        }
        if ("ACCOUNT".equals(kind) && blank(c.creditor().get("accountNumber"))) {
            throw ProblemException.validation("creditor.accountNumber", "is required for an ACCOUNT creditor");
        }
        if (store.find(c.tenantId(), c.paymentId()).isPresent()) {
            throw conflict("Payment order " + c.paymentId() + " already exists.");
        }
        Map<String, Object> creditor = "PROXY".equals(kind) ? proxyCreditor(c) : c.creditor();
        Instant now = clock.instant();
        PaymentOrderV2 order = PaymentOrderV2.create(c.tenantId(), c.paymentId(), c.paymentType(), c.partyId(), c.payeeId(),
                c.debtorAccountId(), c.amount(), creditor, c.remittance(), c.creditorReference(), c.uetr(), c.endToEndId(),
                c.requestedExecutionDate(), now.atZone(businessZone).toLocalDate(), now);
        store.insert(order, c.debtorName());
        String type = order.status() == OrderStateV2.SCHEDULED ? "payments.order.scheduled.v2" : "payments.order.initiated.v2";
        events.orderV2Changed(type, order, null, c.correlationId());
        return view(order);
    }

    /**
     * A PROXY creditor routes by its lookup only (#292). The lookup must be of the order's party, and a resolve-mode one where the
     * payment type requires a name check; it may still be unconfirmed here, because the Process layer confirms it after the order
     * exists. The stored creditor keeps the method, the masked proxy, the lookup id and the masked name, never an account or bank
     * code from the request: those come from the lookup at submission.
     */
    private Map<String, Object> proxyCreditor(Create c) {
        boolean nameCheck = policy.nameCheckRequired(c.paymentType());
        Object id = c.creditor().get("proxyLookupId");
        if (blank(id)) {
            if (nameCheck) {
                throw new NameCheckRequired();
            }
            throw ProblemException.validation("creditor.proxyLookupId", "is required for a PROXY creditor");
        }
        if (lookups == null) {
            throw new IllegalStateException("PROXY creditors need the proxy lookups");
        }
        ProxyLookup lookup = lookups.requireUsable(c.tenantId(), id.toString(), c.partyId(), nameCheck, false);
        if (store.proxyLookupUsed(c.tenantId(), lookup.lookupId())) {
            throw new ProxyLookupMismatch(); // one lookup backs one order; the unique index on pay_order is the backstop
        }
        Object method = c.creditor().get("method");
        Object value = c.creditor().get("value");
        if (c.creditor().get("qrPayload") != null
                || (lookup.method() != null && method != null && !lookup.method().equals(method.toString().trim()))
                || (value != null && !lookup.proxyValue().equals(value.toString().trim()))) {
            throw new ProxyLookupMismatch();
        }
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("kind", "PROXY");
        String storedMethod = lookup.method() != null ? lookup.method() : method == null ? null : method.toString().trim();
        if (storedMethod != null) {
            stored.put("method", storedMethod);
        }
        stored.put("value", lookup.maskedProxyValue());
        stored.put("proxyLookupId", lookup.lookupId());
        if (lookup.payeeNameMasked() != null) {
            stored.put("name", lookup.payeeNameMasked());
        }
        return stored;
    }

    @Override
    public View get(String tenantId, String paymentId) {
        return view(load(tenantId, paymentId));
    }

    @Override
    public Page page(String tenantId, String partyId, List<OrderStateV2> states, String cursor, int limit) {
        List<PaymentOrderV2> rows = store.page(tenantId, partyId, states == null ? List.of() : states, cursor, limit);
        boolean more = rows.size() > limit;
        List<PaymentOrderV2> data = more ? rows.subList(0, limit) : rows;
        String next = more ? cursorOf(data.getLast()) : null;
        return new Page(data.stream().map(o -> new View(o, null)).toList(), next);
    }

    public static String cursorOf(PaymentOrderV2 o) {
        return o.createdAt().toString() + "|" + o.paymentId();
    }

    // ---- channel transitions ----------------------------------------------------------------------------------------

    @Override
    public View transition(String tenantId, String paymentId, Transition t, String correlationId) {
        PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
        Instant now = clock.instant();
        Function<PaymentOrderV2, Change> step = switch (t.step()) {
            case ACTIVATE -> o -> o.move(OrderStateV2.INITIATED, "payments.order.initiated.v2", now);
            case VALIDATE, CLEAR_REVIEW -> o -> o.validated(t.creditorDisplayName(), now);
            case HOLD_FOR_REVIEW -> o -> o.move(OrderStateV2.PENDING_REVIEW, "payments.order.screening-hold.v2", now);
            case BLOCK -> o -> o.blocked(t.reasonCode(), now);
            case REQUEST_AUTHORISATION -> o -> o.move(OrderStateV2.PENDING_AUTH, "payments.order.pending-auth.v2", now);
            case SIGN -> o -> o.signed(t.authorisationRef(), t.authMethod(), t.signedAt(), now);
            case EXPIRE -> o -> o.expired(now);
            case REJECT -> o -> o.rejected(t.reasonCode(), t.reasonMessage(), now);
        };
        if (t.step() == Step.CLEAR_REVIEW && order.status() != OrderStateV2.PENDING_REVIEW) {
            throw conflict("Order " + paymentId + " is " + order.status() + ", not PENDING_REVIEW.");
        }
        if (t.step() == Step.VALIDATE && order.status() != OrderStateV2.INITIATED) {
            throw conflict("Order " + paymentId + " is " + order.status() + ", not INITIATED.");
        }
        return view(commit(apply(order, step), correlationId));
    }

    @Override
    public View authorise(String tenantId, String paymentId, String limitReservationId, String holdReference, String correlationId) {
        String hold = holdReference;
        if (policy.holdsAtChannel() && hold == null) {
            PaymentOrderV2 current = load(tenantId, paymentId);
            if (current.status() == OrderStateV2.AUTHORISED) {
                return view(current);
            }
            if (current.status() != OrderStateV2.VALIDATED) {
                throw conflict("Order " + paymentId + " is " + current.status() + " and cannot be authorised.");
            }
            // The hold is placed before the transaction below. If that transaction fails, the hold stays in the core
            // until its TTL; a retry finds the same hold, because its reference and Idempotency-Key are the paymentId.
            CoreHolds.PlaceOutcome placed = holds.place(tenantId, paymentId, current.debtorAccountId(), current.amount(),
                    clock.instant().plus(policy.holdTtl()));
            if (placed instanceof CoreHolds.Insufficient i) {
                throw ProblemException.unprocessable(i.reasonCode(), "Funds not available", i.detail());
            }
            hold = ((CoreHolds.Placed) placed).holdId();
        }
        String finalHold = hold;
        return tx.inTransaction(() -> {
            PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
            if (order.status() == OrderStateV2.AUTHORISED && limitReservationId.equals(order.limitReservationId())) {
                return view(order);
            }
            return view(commit(apply(order, o -> o.authorised(limitReservationId, finalHold, clock.instant())), correlationId));
        });
    }

    // ---- hub ---------------------------------------------------------------------------------------------------------

    @Override
    public View submitToHub(String tenantId, String paymentId, String key, String correlationId) {
        Claim claim = tx.inTransaction(() -> {
            PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
            SubmissionV2 s = order.submission();
            if (s != null) {
                if (key.equals(s.key())) {
                    return null; // the same call again: answer with the order as it is
                }
                throw new ProblemException(409, "PAYMENT_ALREADY_SUBMITTED", "Already submitted",
                        "Order " + paymentId + " was handed to the hub once; use :query-hub-status.");
            }
            String level = policy.serviceLevel(order.paymentType()).orElseThrow(() -> conflict("No service level for "
                    + order.paymentType()));
            Instant now = clock.instant();
            PaymentOrderV2 next;
            try {
                next = order.submitting(key, level, now.plus(policy.validUntilFor(level)), now);
            } catch (IllegalTransition e) {
                throw conflict(e.getMessage());
            }
            Route route = route(order); // after the state check, so a state error is not hidden behind a missing lookup
            try {
                limits.pinForSubmission(tenantId, order.limitReservationId(), paymentId);
            } catch (LimitReservationLapsed e) {
                throw conflict(e.getMessage());
            }
            store.update(next);
            return new Claim(next, route);
        });
        if (claim == null) {
            return get(tenantId, paymentId);
        }
        SubmitOutcome outcome = hub.submit(tenantId, instruction(claim.order(), claim.route()));
        View result = tx.inTransaction(() -> {
            PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
            Instant now = clock.instant();
            return switch (outcome) {
                case Acknowledged a -> view(commit(order.applyHub(a.update(), now), correlationId));
                case Refused r -> order.status() == OrderStateV2.AUTHORISED
                        ? view(commit(order.refusedByHub(r.reasonCode(), r.reasonMessage(), r.isoReasonCode(), r.hubReference(), now),
                                correlationId))
                        : view(order);
                case Unconfirmed u -> order.status() == OrderStateV2.AUTHORISED && order.submission().hubStatus() == null
                        ? view(commit(order.unconfirmed(now), correlationId))
                        : view(order);
                case Unavailable u -> {
                    if (order.status() == OrderStateV2.AUTHORISED && order.submission().hubStatus() == null) {
                        store.update(order.submissionUndone(now));
                    }
                    yield null;
                }
            };
        });
        if (result == null) {
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "The payment hub is unavailable; nothing was sent. Repeat the call.");
        }
        return result;
    }

    @Override
    public View queryHubStatus(String tenantId, String paymentId, String correlationId) {
        PaymentOrderV2 current = load(tenantId, paymentId);
        if (current.status().isFinal()) {
            return view(current);
        }
        if (!current.status().acceptsHubStatus() || current.submission() == null) {
            throw conflict("Order " + paymentId + " is " + current.status() + " and was not handed to the hub.");
        }
        StatusAnswer answer;
        try {
            answer = hub.status(tenantId, current.endToEndId());
        } catch (PaymentHub.HubDown e) {
            throw ProblemException.unavailable("HUB_UNAVAILABLE", "The payment hub did not answer the status query.");
        }
        return tx.inTransaction(() -> {
            PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
            Instant now = clock.instant();
            Change c = answer.update().status() == HubStatus.NOT_FOUND
                    ? order.notFound(answer.finalStatus(), answer.submissionSeen(), policy.clockSkewGrace(), now)
                    : order.applyHub(answer.update(), now);
            return view(commit(c, correlationId));
        });
    }

    @Override
    public View markStatusUnknown(String tenantId, String paymentId, String correlationId) {
        PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
        if (order.status() == OrderStateV2.UNKNOWN) {
            return view(order);
        }
        return view(commit(apply(order, o -> o.statusUnknown(clock.instant())), correlationId));
    }

    @Override
    public View resolve(String tenantId, String paymentId, Resolve r, String correlationId) {
        if (r.makerId().equals(r.checkerId())) {
            throw ProblemException.unprocessable("FOUR_EYES_REQUIRED", "Four-eyes approval required",
                    "The checker must be a different user from the maker.");
        }
        if (!r.settled() && blank(r.reasonCode())) {
            throw ProblemException.validation("reasonCode", "is required for FAILED");
        }
        PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
        return view(commit(apply(order, o -> o.resolved(r.settled(), r.reasonCode(), clock.instant())), correlationId));
    }

    @Override
    public boolean applyHubEvent(String tenantId, String eventId, String eventType, String paymentId, HubUpdate update,
                                 String correlationId) {
        return tx.inTransaction(() -> {
            if (!store.firstSeenHubEvent(tenantId, eventId, eventType, paymentId)) {
                return false;
            }
            var found = store.findForUpdate(tenantId, paymentId);
            if (found.isEmpty()) {
                LOG.warn("hub event {} for unknown order {} kept in the inbox only", eventId, paymentId);
                return false;
            }
            Change c = found.get().applyHub(update, clock.instant());
            commit(c, correlationId);
            return c.changed();
        });
    }

    /**
     * Claims the holds due for release with {@code FOR UPDATE SKIP LOCKED} and a lease, so two replicas never release the
     * same hold; the core call runs outside any transaction, and a failure leaves the lease to lapse and the row to be
     * claimed again. The core-acl release is idempotent on the hold too (a hold already released counts as done).
     */
    @Override
    public int releaseHolds(int batch) {
        int released = 0;
        Instant now = clock.instant();
        List<PaymentOrderV2> claimed = tx.inTransaction(() -> store.claimHoldsToRelease(batch, now, now.plus(policy.holdReleaseLease())));
        for (PaymentOrderV2 o : claimed) {
            try {
                holds.release(o.tenantId(), o.holdReference(), o.paymentId());
                tx.inTransaction(() -> {
                    store.findForUpdate(o.tenantId(), o.paymentId()).filter(cur -> !cur.holdReleased()).ifPresent(cur -> {
                        PaymentOrderV2 done = cur.holdReleased(clock.instant());
                        store.update(done);
                        if (RELEASE_LIMIT.contains(done.status())) {
                            events.orderV2Changed(COMPENSATED, done, null, null);
                        }
                    });
                    return null;
                });
                released++;
            } catch (RuntimeException e) {
                LOG.warn("could not release hold {} of order {}; will retry: {}", o.holdReference(), o.paymentId(), e.toString());
            }
        }
        return released;
    }

    // ---- helpers ---------------------------------------------------------------------------------------------------

    /** Where the hub sends the money: the order's own creditor, or for PROXY the destination its lookup keeps (#292). */
    private record Route(String kind, String accountNumber, String bankCode, String name, String proxyLookupId) {
    }

    /** The order claimed for submission and where it goes, both read in the claim's transaction. */
    private record Claim(PaymentOrderV2 order, Route route) {
    }

    /**
     * For a PROXY order, the lookup must be confirmed and unexpired before anything is sent (409 otherwise). A resolve-mode lookup
     * goes as the hub's own lookup reference; a record-mode lookup goes as the account it stored. Nothing comes from the request.
     */
    private Route route(PaymentOrderV2 o) {
        if (!"PROXY".equals(o.creditorKind())) {
            return new Route(o.creditorKind(), o.creditorField("accountNumber"), o.creditorField("bankCode"), o.creditorField("name"),
                    o.creditorField("proxyLookupId"));
        }
        ProxyLookup l;
        try {
            l = lookups.get(o.tenantId(), o.creditorField("proxyLookupId"));
        } catch (ProxyLookupNotFound e) {
            throw conflict("Order " + o.paymentId() + " has no proxy lookup to route by.");
        }
        if (l.status() != ProxyLookupStatus.CONFIRMED || !clock.instant().isBefore(l.expiresAt())) {
            throw conflict("Order " + o.paymentId() + " needs a confirmed, unexpired proxy lookup; nothing was sent.");
        }
        return l.hubLookupId() != null
                ? new Route("PROXY", null, null, l.payeeNameMasked(), l.hubLookupId())
                : new Route("ACCOUNT", l.accountNumber(), l.bankCode(), l.payeeNameMasked(), null);
    }

    private Instruction instruction(PaymentOrderV2 o, Route r) {
        String debtorName = store.debtorName(o.tenantId(), o.paymentId()).orElse(null);
        return new Instruction(o.paymentId(), o.endToEndId(), o.uetr(), o.submission().serviceLevel(), o.amount(),
                o.requestedExecutionDate(), o.submission().validUntil(), o.debtorAccountId(), debtorName, r.kind(),
                r.accountNumber(), r.bankCode(), r.name(), r.proxyLookupId(), o.remittance(), o.holdReference());
    }

    private Change apply(PaymentOrderV2 order, Function<PaymentOrderV2, Change> step) {
        try {
            return step.apply(order);
        } catch (IllegalTransition e) {
            throw conflict(e.getMessage());
        }
    }

    /**
     * Stores the new order, ends its limit reservation when the order reaches an outcome, and appends its events, all in
     * the current transaction. SETTLED consumes the reservation; FAILED, REJECTED and EXPIRED release it; RETURNED keeps
     * it consumed, because the limit counts what was paid that day. When nothing is left to give back, the order's
     * {@value #COMPENSATED} goes out in the same transaction.
     */
    private PaymentOrderV2 commit(Change c, String correlationId) {
        if (c.order() != null) {
            store.update(c.order());
            PaymentOrderV2 o = c.order();
            if (o.status() != c.previous()) {
                if (o.status() == OrderStateV2.SETTLED) {
                    limits.consumeOnSettlement(o.tenantId(), o.limitReservationId(), o.paymentId(), correlationId);
                } else if (RELEASE_LIMIT.contains(o.status())) {
                    limits.releaseOnFailure(o.tenantId(), o.limitReservationId(), o.paymentId(), correlationId);
                }
            }
        }
        OrderStateV2 previous = c.previous();
        List<String> types = new ArrayList<>(c.events());
        for (String type : types) {
            events.orderV2Changed(type, c.order(), previous, correlationId);
            previous = c.order().status();
        }
        if (c.order() != null && c.order().status() != c.previous() && compensatedNow(c.order())) {
            events.orderV2Changed(COMPENSATED, c.order(), null, correlationId);
        }
        return c.order();
    }

    /**
     * True when the order has just reached FAILED, REJECTED or EXPIRED, held something (a limit reservation or a hold), and
     * has nothing left to give back: the reservation was released above, and no hold waits for the release job. An order
     * whose hold still waits gets {@value #COMPENSATED} from {@link #releaseHolds} instead.
     */
    private static boolean compensatedNow(PaymentOrderV2 o) {
        boolean heldSomething = o.limitReservationId() != null || o.holdReference() != null;
        return RELEASE_LIMIT.contains(o.status()) && heldSomething && !o.holdNeedsRelease();
    }

    private View view(PaymentOrderV2 o) {
        if (NOT_COUNTED.contains(o.status())) {
            return new View(o, null);
        }
        String currency = o.amount().currency().getCurrencyCode();
        return new View(o, store.liveTotal(o.tenantId(), o.partyId(), o.paymentType(), o.businessDate(), currency));
    }

    private PaymentOrderV2 load(String tenantId, String paymentId) {
        return store.find(tenantId, paymentId).orElseThrow(() -> notFound(paymentId));
    }

    private PaymentOrderV2 loadForUpdate(String tenantId, String paymentId) {
        return store.findForUpdate(tenantId, paymentId).orElseThrow(() -> notFound(paymentId));
    }

    private static ProblemException notFound(String paymentId) {
        return ProblemException.notFound("PAYMENT_NOT_FOUND", "Payment order " + paymentId + " not found.");
    }

    private static ProblemException conflict(String detail) {
        return ProblemException.conflict("PAYMENT_STATE_CONFLICT", detail);
    }

    private static boolean blank(Object v) {
        return v == null || v.toString().isBlank();
    }
}
