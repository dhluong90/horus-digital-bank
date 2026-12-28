package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.in.OrderV2Steps;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Done;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Exceeded;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Refused;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Reserved;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
import com.horus.bap.paymentprocess.domain.model.LimitRefusal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Payment Order v2 steps and the hub wait decision (ADR-0008, D-082, D-083). */
public class OrderV2StepsService implements OrderV2Steps {

    private static final java.util.Set<String> ENDED_UNPAID = java.util.Set.of("REJECTED", "EXPIRED");

    /**
     * How the process waits for the hub, for one tenant.
     *
     * @param statusTimeout   time after submission before the first status query, unless an event settled the order first;
     *                        also how long an order may stay unsubmitted before it goes to repair
     * @param maxQueries      status queries before the order is marked UNKNOWN and goes to repair
     * @param pendingDeadline how long the hub may report the order pending (PDNG, stand-in) before it goes to repair
     * @param tick            time between two reads of a waiting order
     * @param pendingTick     time between two reads while the hub reports the order pending
     *
     * <p>Every value has a ceiling, so a typo such as {@code PT30D} for {@code PT30M} cannot keep an order (and the
     * customer's held funds) out of repair: a tick or pending tick of at most {@link #MAX_TICK}, a status timeout of at
     * most {@link #MAX_STATUS_TIMEOUT}, a pending deadline of at most {@link #MAX_PENDING_DEADLINE} and at most
     * {@link #MAX_QUERIES} queries. The tick may not exceed the status timeout, nor the pending tick the pending deadline.
     */
    public record HubWaitPolicy(Duration statusTimeout, int maxQueries, Duration pendingDeadline, Duration tick,
                                Duration pendingTick) {

        public static final Duration MAX_TICK = Duration.ofMinutes(5);
        public static final Duration MAX_STATUS_TIMEOUT = Duration.ofMinutes(10);
        public static final Duration MAX_PENDING_DEADLINE = Duration.ofHours(24);
        public static final int MAX_QUERIES = 10;

        public HubWaitPolicy {
            requireBetween("statusTimeout", statusTimeout, MAX_STATUS_TIMEOUT);
            requireBetween("pendingDeadline", pendingDeadline, MAX_PENDING_DEADLINE);
            requireBetween("tick", tick, MAX_TICK);
            requireBetween("pendingTick", pendingTick, MAX_TICK);
            if (maxQueries < 1 || maxQueries > MAX_QUERIES) {
                throw new IllegalArgumentException("maxQueries must be between 1 and " + MAX_QUERIES + ", was " + maxQueries);
            }
            if (tick.compareTo(statusTimeout) > 0) {
                throw new IllegalArgumentException("tick " + tick + " must not exceed statusTimeout " + statusTimeout);
            }
            if (pendingTick.compareTo(pendingDeadline) > 0) {
                throw new IllegalArgumentException("pendingTick " + pendingTick + " must not exceed pendingDeadline " + pendingDeadline);
            }
        }

        private static void requireBetween(String name, Duration d, Duration max) {
            if (d == null || d.isNegative() || d.isZero()) {
                throw new IllegalArgumentException(name + " must be a positive duration");
            }
            if (d.compareTo(max) > 0) {
                throw new IllegalArgumentException(name + " must be at most " + max + ", was " + d);
            }
        }
    }

    /** The hub wait policy of a tenant; a tenant without its own settings gets the defaults. */
    @FunctionalInterface
    public interface HubWaitPolicies {
        HubWaitPolicy forTenant(String tenantId);
    }

    public static final String PER_PAYMENT_LIMIT_EXCEEDED = LimitRefusal.PER_PAYMENT;
    public static final String STATUS_UNKNOWN = "STATUS_UNKNOWN";
    public static final String HUB_PENDING_TOO_LONG = "HUB_PENDING_TOO_LONG";
    public static final String HUB_NOT_SUBMITTED = "HUB_NOT_SUBMITTED";

    private final OrdersV2Gateway orders;
    private final CustomerGateway customers;
    private final HubWaitPolicies policies;
    private final Clock clock;
    private final CaseStore cases;

    /** Without the cases: for the tests of steps that do not touch them. */
    public OrderV2StepsService(OrdersV2Gateway orders, CustomerGateway customers, HubWaitPolicies policies, Clock clock) {
        this(orders, customers, policies, clock, null);
    }

    public OrderV2StepsService(OrdersV2Gateway orders, CustomerGateway customers, HubWaitPolicies policies, Clock clock, CaseStore cases) {
        this.cases = cases;
        this.orders = orders;
        this.customers = customers;
        this.policies = policies;
        this.clock = clock;
    }

    /** One policy for every tenant. */
    public OrderV2StepsService(OrdersV2Gateway orders, CustomerGateway customers, HubWaitPolicy policy, Clock clock) {
        this(orders, customers, tenantId -> policy, clock);
    }

    @Override
    public Order create(String tenantId, String key, NewOrder order) {
        String name = order.debtorName();
        if (name == null) {
            name = customers.partyFacts(tenantId, order.partyId()).map(CustomerGateway.PartyFacts::fullName)
                    .filter(n -> !n.isBlank()).orElse(null);
        }
        // The channel may leave the end-to-end id out; the hub needs one, so the payment id (at most 35 characters) stands in.
        String endToEndId = order.endToEndId() == null || order.endToEndId().isBlank() ? order.paymentId() : order.endToEndId();
        return orders.create(tenantId, key, order.withDebtorName(name).withEndToEndId(endToEndId));
    }

    @Override
    public Order read(String tenantId, String paymentId) {
        return orders.get(tenantId, paymentId);
    }

    @Override
    public Order readAgain(String tenantId, String paymentId) {
        Order order = orders.get(tenantId, paymentId);
        if (order.amount() == null) {
            throw new IllegalStateException("payments answered order " + paymentId + " without an amount");
        }
        cases.changeAmount(tenantId, paymentId, order.amount());
        return order;
    }

    @Override
    public Order validate(String tenantId, String key, String paymentId) {
        return orders.validate(tenantId, key, paymentId);
    }

    @Override
    public Order reject(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        return orders.reject(tenantId, key, paymentId, reasonCode, reasonMessage == null ? reasonCode : reasonMessage);
    }

    @Override
    public boolean rejectUnlessEnded(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        var outcome = orders.rejectIfOpen(tenantId, key, paymentId, reasonCode, reasonMessage == null ? reasonCode : reasonMessage);
        if (outcome instanceof OrdersV2Gateway.Refused refused) {
            String status = orders.get(tenantId, paymentId).status();
            if (!ENDED_UNPAID.contains(status)) {
                throw new IllegalStateException("payments did not reject the order (" + refused.refusal().code() + "), which is " + status);
            }
            return false;
        }
        return true;
    }

    @Override
    public Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId, boolean waitsForDecision) {
        return orders.holdForReview(tenantId, key, paymentId, reviewCaseId, waitsForDecision);
    }

    @Override
    public Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId) {
        return orders.block(tenantId, key, paymentId, reasonCode, reviewCaseId);
    }

    @Override
    public Map<String, Object> reserveLimit(String tenantId, String key, String partyId, String paymentType, String paymentId,
                                            Money amount, Money dailyLimit, Money perPaymentLimit, String channel) {
        if (perPaymentLimit != null) {
            // Fail closed: a cap in another currency than the payment cannot be compared, so the step fails and nothing is reserved.
            if (!perPaymentLimit.currency().equals(amount.currency())) {
                throw new IllegalArgumentException("the per-payment limit is in " + perPaymentLimit.currency() + ", not " + amount.currency());
            }
            if (amount.compareTo(perPaymentLimit) > 0) {
                return result("EXCEEDED", PER_PAYMENT_LIMIT_EXCEEDED, "This payment is over the per-payment limit of "
                        + String.format(java.util.Locale.ROOT, "%s %,.2f", perPaymentLimit.currency().getCurrencyCode(), perPaymentLimit.amount())
                        + " for this type of payment.", Map.of("reservationId", ""));
            }
        }
        return switch (orders.reserveLimit(tenantId, key, partyId, paymentType, paymentId, amount, dailyLimit, channel)) {
            case Reserved r -> result("RESERVED", "", "", Map.of("reservationId", r.reservationId()));
            case Exceeded e -> result("EXCEEDED", e.reasonCode(), e.reasonMessage(), Map.of("reservationId", ""));
        };
    }

    @Override
    public Optional<LimitPosition> limitPosition(String tenantId, String partyId, String limitType, String currency, String channel) {
        return orders.limitPosition(tenantId, partyId, limitType, currency, channel);
    }

    @Override
    public void releaseLimit(String tenantId, String key, String paymentId) {
        orders.releaseLimit(tenantId, key, "pay:" + paymentId);
    }

    @Override
    public Map<String, Object> authorise(String tenantId, String key, String paymentId, String limitReservationId) {
        return switch (orders.authorise(tenantId, key, paymentId, limitReservationId)) {
            case Done d -> result("AUTHORISED", "", "", Map.of());
            case Refused r -> result("REFUSED", r.refusal().code(),
                    r.refusal().message() == null ? r.refusal().code() : r.refusal().message(), Map.of());
        };
    }

    @Override
    public Order submitToHub(String tenantId, String key, String paymentId) {
        return orders.submitToHub(tenantId, key, paymentId);
    }

    @Override
    public Map<String, Object> hubWaitStart() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", "WAIT");
        m.put("queries", 0);
        m.put("reasonCode", "");
        m.put("status", "");
        m.put("pending", false);
        m.put("readAt", "");
        m.put("waitingSince", clock.instant().toString());
        return m;
    }

    @Override
    public boolean hubTickDue(String tenantId, Instant readAt, boolean pending) {
        if (readAt == null) {
            return true;
        }
        HubWaitPolicy policy = policies.forTenant(tenantId);
        Duration interval = pending ? policy.pendingTick() : policy.tick();
        return !clock.instant().isBefore(readAt.plus(interval));
    }

    @Override
    public Map<String, Object> hubCheck(String tenantId, String paymentId, int queries, Instant waitingSince) {
        HubWaitPolicy policy = policies.forTenant(tenantId);
        Instant now = clock.instant();
        Instant since = waitingSince == null ? now : waitingSince;
        Order o = orders.get(tenantId, paymentId);
        Map<String, Object> decided = decided(o, queries, now, since);
        if (decided != null) {
            return decided;
        }
        if (o.submittedAt() == null) {
            // Nothing was handed to the hub, so there is nothing to query and nothing is ever resubmitted (D-082).
            return Duration.between(since, now).compareTo(policy.statusTimeout()) >= 0
                    ? check("REPAIR", queries, HUB_NOT_SUBMITTED, o, now, since) : wait(o, queries, now, since);
        }
        Duration elapsed = Duration.between(o.submittedAt(), now);
        if (o.hubPending()) {
            return elapsed.compareTo(policy.pendingDeadline()) > 0
                    ? check("REPAIR", queries, HUB_PENDING_TOO_LONG, o, now, since) : wait(o, queries, now, since);
        }
        if (elapsed.compareTo(policy.statusTimeout()) < 0) {
            return wait(o, queries, now, since);
        }
        if (queries < policy.maxQueries()) {
            int asked = queries + 1;
            Order answered;
            try {
                answered = orders.queryHubStatus(tenantId, paymentId + ":query:" + asked, paymentId);
            } catch (DownstreamUnavailableException e) {
                return wait(o, queries, now, since); // the hub did not answer; this query does not count
            }
            Map<String, Object> after = decided(answered, asked, now, since);
            return after != null ? after : wait(answered, asked, now, since);
        }
        return switch (orders.markStatusUnknown(tenantId, paymentId + ":unknown", paymentId)) {
            case Done d -> check("REPAIR", queries, STATUS_UNKNOWN, d.order(), now, since);
            case Refused r -> wait(o, queries, now, since); // the hub reported it pending in the meantime
        };
    }

    private static Map<String, Object> decided(Order o, int queries, Instant now, Instant since) {
        if (o.settled()) {
            return check("SETTLED", queries, "", o, now, since);
        }
        if (o.failed()) {
            return check("FAILED", queries, reason(o), o, now, since);
        }
        if (o.unknown()) {
            return check("REPAIR", queries, STATUS_UNKNOWN, o, now, since);
        }
        return null;
    }

    private static String reason(Order o) {
        return HubRefusalReason.of(o.reasonCode(), o.isoReasonCode());
    }

    private static Map<String, Object> wait(Order o, int queries, Instant now, Instant since) {
        return check("WAIT", queries, "", o, now, since);
    }

    private static Map<String, Object> check(String action, int queries, String reasonCode, Order o, Instant now, Instant since) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("action", action);
        m.put("queries", queries);
        m.put("reasonCode", reasonCode);
        m.put("status", o.status());
        m.put("pending", o.hubPending());
        m.put("readAt", now.toString());
        m.put("waitingSince", since.toString());
        return m;
    }

    private static Map<String, Object> result(String outcome, String reasonCode, String reasonMessage, Map<String, Object> extra) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("outcome", outcome);
        m.put("reasonCode", reasonCode == null ? "" : reasonCode);
        m.put("reasonMessage", reasonMessage == null ? "" : reasonMessage);
        m.putAll(extra);
        return m;
    }
}
