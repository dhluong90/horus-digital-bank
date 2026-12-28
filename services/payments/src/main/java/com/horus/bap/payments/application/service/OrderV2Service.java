package com.horus.bap.payments.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ControlGate;
import com.horus.bap.payments.application.port.in.OrderReturnHooks;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.out.BillReferenceProtector;
import com.horus.bap.payments.application.port.out.BillerDirectory;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.domain.model.Biller;
import com.horus.bap.payments.domain.model.BillerStatus;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import com.horus.bap.payments.application.port.out.PayeeRegistry;
import com.horus.bap.payments.application.port.out.EventPublisher;
import com.horus.bap.payments.application.port.out.OrderV2Store;
import com.horus.bap.payments.application.port.out.PaymentHub;
import com.horus.bap.payments.application.port.out.PaymentHub.Acknowledged;
import com.horus.bap.payments.application.port.out.PaymentHub.Instruction;
import com.horus.bap.payments.application.port.out.PaymentHub.ProxyFound;
import com.horus.bap.payments.application.port.out.PaymentHub.Refused;
import com.horus.bap.payments.application.port.out.PaymentHub.StatusAnswer;
import com.horus.bap.payments.application.port.out.PaymentHub.SubmitOutcome;
import com.horus.bap.payments.application.port.out.PaymentHub.Unavailable;
import com.horus.bap.payments.application.port.out.PaymentHub.Unconfirmed;
import com.horus.bap.payments.application.port.out.Transactions;
import com.horus.bap.payments.domain.model.ProxyLookup;
import com.horus.bap.payments.domain.model.QrFacts;
import com.horus.bap.payments.domain.model.ProxyLookupStatus;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.OrderStateV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2.Change;
import com.horus.bap.payments.domain.model.v2.PaymentOrderV2.IllegalTransition;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import com.horus.bap.payments.domain.model.v2.SubmissionV2;
import com.horus.bap.payments.domain.model.v2.BusinessCalendar;
import com.horus.bap.payments.domain.model.v2.Recurrence;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
    private static final String CANCELLED_BY_CUSTOMER = "CANCELLED_BY_CUSTOMER";
    private static final String PROXY_CHANGED_DETAIL = "The payee behind this proxy has changed since you confirmed the name. Nothing was sent. Look the proxy up again.";
    private static final String RECHECK_LIMIT_DETAIL = "The payee of this order was re-checked too many times. Nothing was sent. Look the proxy up again and start a new order.";
    private static final Set<String> CREDITOR_KINDS = Set.of("ACCOUNT", "PROXY", "BILLER", "OVERSEAS");

    /** No key: a bill reference is refused rather than stored in clear. */
    private static final BillReferenceProtector UNCONFIGURED = new BillReferenceProtector() {
        @Override
        public String seal(String tenantId, String reference) {
            throw new IllegalStateException("no bill reference key is configured");
        }

        @Override
        public String open(String tenantId, String sealed) {
            throw new IllegalStateException("no bill reference key is configured");
        }

        @Override
        public String blindIndex(String tenantId, String reference) {
            throw new IllegalStateException("no bill reference key is configured");
        }
    };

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
    private final CustomerStepUp stepUp;
    private final PayeeRegistry payees;
    private final String orderSignAction;
    private final ControlGate gate;
    private final BillerDirectory billers;
    private final Scheduling scheduling;
    private final BillReferenceProtector references;

    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, stepUp, orderSignAction, null);
    }

    /** @param lookups the proxy lookups a PROXY creditor routes by (#292); null where no PROXY order is made */
    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction, ProxyLookupUseCase lookups) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, stepUp, orderSignAction, lookups, PayeeRegistry.NONE);
    }

    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction, ProxyLookupUseCase lookups, PayeeRegistry payees) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, stepUp, orderSignAction, lookups, payees,
                (tenantId, partyId, paymentType) -> java.util.Optional.empty());
    }

    /** @param gate the kill switch, freeze and operator block read before an order exists; the shorter constructors are for tests with no controls */
    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction, ProxyLookupUseCase lookups, PayeeRegistry payees, ControlGate gate) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, stepUp, orderSignAction, lookups, payees, gate,
                BillerDirectory.NONE);
    }

    /** @param billers the directory a BILLER creditor is checked and routed by (#310); the shorter constructors make no BILLER order */
    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction, ProxyLookupUseCase lookups, PayeeRegistry payees, ControlGate gate,
                          BillerDirectory billers) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, stepUp, orderSignAction, lookups, payees, gate,
                billers, UNCONFIGURED, Scheduling.OFF);
    }

    /** @param references seals the bill reference of a BILLER creditor (#310); the shorter constructors make no BILLER order that needs it */
    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction, ProxyLookupUseCase lookups, PayeeRegistry payees, ControlGate gate,
                          BillerDirectory billers, BillReferenceProtector references) {
        this(store, events, hub, holds, limits, tx, policy, clock, businessZone, stepUp, orderSignAction, lookups, payees, gate,
                billers, references, Scheduling.OFF);
    }

    /** @param scheduling what the profile and the calendar say about dated and recurring orders (#311, #312); OFF refuses a dated order */
    public OrderV2Service(OrderV2Store store, EventPublisher events, PaymentHub hub, CoreHolds holds, OrderLimits limits,
                          Transactions tx, OrderV2Policy policy, Clock clock, ZoneId businessZone, CustomerStepUp stepUp,
                          String orderSignAction, ProxyLookupUseCase lookups, PayeeRegistry payees, ControlGate gate,
                          BillerDirectory billers, BillReferenceProtector references, Scheduling scheduling) {
        this.scheduling = scheduling;
        this.references = references;
        this.billers = billers;
        this.gate = gate;
        this.payees = payees;
        this.lookups = lookups;
        this.stepUp = stepUp;
        this.orderSignAction = orderSignAction;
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

    private volatile OrderReturnHooks returnHooks;
    private volatile java.util.function.Supplier<PlanAlerts> planAlerts = () -> null;
    private volatile java.util.function.Supplier<com.horus.bap.payments.application.port.in.OrderRepairHooks> repairHooks = () -> null;

    /** Wires the repair queue of #328: an order that becomes UNKNOWN opens a case, and one that leaves UNKNOWN closes it. Looked up at use, so the queue may depend on this service. */
    public void useRepairHooks(java.util.function.Supplier<com.horus.bap.payments.application.port.in.OrderRepairHooks> hooks) {
        this.repairHooks = hooks;
    }

    private volatile java.util.function.Supplier<com.horus.bap.payments.application.port.in.OrderHoldHooks> holdHooks = () -> null;
    private volatile java.util.function.Supplier<com.horus.bap.payments.application.port.in.HeldPaymentTimes> holdTimes = () -> null;

    /** Wires the hold for a check (#674): it learns when a hold begins and ends, and says when it ends. Looked up at use, as above. */
    public void useHoldHooks(java.util.function.Supplier<com.horus.bap.payments.application.port.in.OrderHoldHooks> hooks,
                             java.util.function.Supplier<com.horus.bap.payments.application.port.in.HeldPaymentTimes> times) {
        this.holdHooks = hooks;
        this.holdTimes = times;
    }

    private volatile NameCheckRenewal nameCheckRenewal;

    /** Wires the renewed name check of a released payment (#701). Not set in unit tests that release nothing. */
    public void useNameCheckRenewal(NameCheckRenewal renewal) {
        this.nameCheckRenewal = renewal;
    }

    private volatile CoreAccounts accounts;

    /** Wires the core's account owners, to know a payment to the customer's own account. Not set: no account counts as the customer's own. */
    public void useAccounts(CoreAccounts coreAccounts) {
        this.accounts = coreAccounts;
    }

    private volatile OverseasOrders overseas;

    /** Wires the overseas creditor of M6 (#333 to #335): the corridor profile and the firm quote. Not set where no overseas type exists. */
    public void useOverseas(OverseasOrders overseasOrders) {
        this.overseas = overseasOrders;
    }

    private OverseasOrders overseas() {
        OverseasOrders o = overseas;
        if (o == null) {
            throw ProblemException.unprocessable("CREDITOR_KIND_NOT_ALLOWED", "Creditor not allowed", "This bank does not pay overseas.");
        }
        return o;
    }

    /** Tells the customer when a payment of a repeating plan did not go through. */
    public void usePlanAlerts(java.util.function.Supplier<PlanAlerts> alerts) {
        this.planAlerts = alerts;
    }

    /** Wires the return handling of #320: an early return is held, and an applied one alerts the customer. Not set in unit tests. */
    public void useReturnHooks(OrderReturnHooks hooks) {
        this.returnHooks = hooks;
    }

    /**
     * Finds the biller of a BILLER creditor before any transaction opens (#310): the directory may call the card and loan processor,
     * and that call must not hold a pooled connection or the idempotency claim. Other creditors come back unchanged.
     */
    @Override
    public Create resolve(Create c) {
        Object kind = c.creditor() == null ? null : c.creditor().get("kind");
        if (!"BILLER".equals(kind) || c.biller() != null) {
            return c;
        }
        // The same refusals create makes before it looks at the creditor, so the answer does not depend on which call meets them first.
        if (policy.serviceLevel(c.paymentType()).isEmpty() || policy.inactiveTypes().contains(c.paymentType())
                || policy.nameCheckRequired(c.paymentType())) {
            return c;
        }
        Object code = c.creditor().get("billerCode");
        if (blank(code)) {
            throw ProblemException.validation("creditor.billerCode", "is required for a BILLER creditor");
        }
        Biller biller;
        try {
            biller = billers.find(c.tenantId(), code.toString().trim()).filter(b -> b.status() == BillerStatus.ACTIVE).orElse(null);
        } catch (CoreAccounts.CoreUnavailable e) {
            LOG.warn("order {} not created: the biller directory could not be read ({})", c.paymentId(), e.getMessage());
            throw ProblemException.unavailable("BILLER_DIRECTORY_UNAVAILABLE", "The biller could not be checked, so nothing was created. Repeat the call.");
        }
        if (biller == null) {
            throw ProblemException.unprocessable("BILLER_NOT_FOUND", "Biller not found", "This biller is not available.");
        }
        return c.withBiller(biller);
    }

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
        refuseWhenStopped(c);
        Object kind = c.creditor() == null ? null : c.creditor().get("kind");
        if (kind == null || !CREDITOR_KINDS.contains(kind.toString())) {
            throw ProblemException.validation("creditor.kind", "must be one of " + CREDITOR_KINDS);
        }
        if (policy.nameCheckRequired(c.paymentType()) && !"PROXY".equals(kind)
                && !("OVERSEAS".equals(kind) && overseas != null && overseas.handles(c.paymentType()))) {
            throw new NameCheckRequired(); // a type that needs a name check pays only a PROXY creditor (or its overseas type) backed by a lookup
        }
        if ("ACCOUNT".equals(kind) && blank(c.creditor().get("accountNumber"))) {
            throw ProblemException.validation("creditor.accountNumber", "is required for an ACCOUNT creditor");
        }
        if (store.find(c.tenantId(), c.paymentId()).isPresent()) {
            throw conflict("Payment order " + c.paymentId() + " already exists.");
        }
        Map<String, Object> creditor = switch (kind.toString()) {
            case "PROXY" -> proxyCreditor(c);
            case "BILLER" -> billerCreditor(resolve(c));
            case "OVERSEAS" -> overseas().creditor(c, clock.instant());
            default -> accountCreditor(c.creditor());
        };
        Instant now = clock.instant();
        LocalDate today = now.atZone(businessZone).toLocalDate();
        StandingInstruction seen = occurrenceOf(c, false);
        LocalDate runOn = seen != null ? occurrenceDate(c, seen, today) : executionDate(c, today);
        if (seen != null) {
            requireSamePlan(seen, c, creditor);
        }
        PlanApproval approval = seen == null ? PlanApproval.NOT_NEEDED : approvalOf(seen); // may ask customer: before the transaction
        if (approval.missing()) {
            throw ProblemException.unprocessable("APPROVAL_MISSING", "Approval missing",
                    "The customer never confirmed this repeating payment, so nothing was made.");
        }
        PaymentOrderV2 made = PaymentOrderV2.create(c.tenantId(), c.paymentId(), c.paymentType(), c.partyId(), c.payeeId(),
                c.debtorAccountId(), c.amount(), creditor, c.remittance(), c.creditorReference(), c.uetr(), c.endToEndId(),
                runOn, today, now);
        PaymentOrderV2 order = approval.ref() == null ? made : made.approvedWith(approval.ref(), approval.method(), approval.at());
        // The order, its link to the plan, the plan itself and the event commit together: a refused occurrence leaves nothing behind.
        Schedule link = tx.inTransaction(() -> {
            // The plan is locked before anything else is written, as stop, skip, the amount change and the report of a missed payment do,
            // so none of them waits for the other in turn. What was read without the lock is checked again: a stop, a new amount or a
            // report just before is seen here.
            StandingInstruction existing = occurrenceOf(c, true);
            if (existing != null) {
                occurrenceDate(c, existing, today);
                requireSamePlan(existing, c, creditor);
            }
            store.insert(order, c.debtorName());
            if ("OVERSEAS".equals(kind.toString())) {
                overseas().bind(order, now); // the quote is taken in the transaction that stores the order, once
            }
            Schedule linked = null;
            if (existing != null) {
                int occurrence = c.schedule().occurrence();
                if (!scheduling.instructions().linkOrder(c.tenantId(), existing.instructionId(), occurrence, c.paymentId(), now)) {
                    throw ProblemException.conflict("OCCURRENCE_ALREADY_PAID", "This occurrence already has a payment.");
                }
                linked = new Schedule(null, existing.instructionId(), occurrence);
                scheduling.instructions().purgeReferenceWhenDone(c.tenantId(), existing.instructionId());
            } else if (c.schedule() != null && c.schedule().recurrence() != null) {
                linked = startInstruction(c, order, now);
            }
            String type = order.status() == OrderStateV2.SCHEDULED ? "payments.order.scheduled.v2" : "payments.order.initiated.v2";
            events.orderV2Changed(type, order, null, c.correlationId());
            return linked;
        });
        return new View(order, view(order).projectedDailyTotal(), link);
    }

    /** The approval a later order of a plan carries: found, not needed, or missing. */
    private record PlanApproval(boolean missing, String ref, String method, Instant at) {
        static final PlanApproval NOT_NEEDED = new PlanApproval(false, null, null, null);
        static final PlanApproval MISSING = new PlanApproval(true, null, null, null);
    }

    @Override
    public boolean approvalMissing(StandingInstruction plan) {
        return approvalOf(plan).missing();
    }

    @Override
    public java.util.Map<String, String> firstPayments(String tenantId, java.util.List<String> instructionIds) {
        return scheduling.instructions().firstOrders(tenantId, instructionIds);
    }

    /**
     * The customer approves a plan once, with its first payment, or again when the amount goes up (D-122). A plan whose first payment was
     * never confirmed has no approval at all. Where nothing was confirmed, the amount floor and the payee say whether something had to be.
     */
    private PlanApproval approvalOf(StandingInstruction plan) {
        PaymentOrderV2 first = scheduling.instructions().orderOf(plan.tenantId(), plan.instructionId(), 1)
                .flatMap(id -> store.find(plan.tenantId(), id)).orElse(null);
        if (first == null || first.status() == OrderStateV2.PENDING_AUTH || neverApproved(first)) {
            return PlanApproval.MISSING;
        }
        if (first.authorisationRef() != null && plan.amount().minorUnits() <= first.amount().minorUnits()) {
            return new PlanApproval(false, first.authorisationRef(), first.authMethod(), first.signedAt());
        }
        var raise = scheduling.instructions().raiseApproval(plan.tenantId(), plan.instructionId());
        if (raise.isPresent()) {
            return new PlanApproval(false, raise.get().authorisationRef(), null, raise.get().at());
        }
        if (policy.signatureRequired(plan.paymentType(), plan.amount()) || first.authorisedAt() == null && paysNewPayee(first)) {
            return PlanApproval.MISSING;
        }
        return PlanApproval.NOT_NEEDED;
    }

    /** The first payment ended before the customer could approve it: not confirmed in time, or refused because the device was too new. */
    static boolean neverApproved(PaymentOrderV2 first) {
        return first.status() == OrderStateV2.EXPIRED
                || first.status() == OrderStateV2.REJECTED && DEVICE_TOO_NEW.equals(first.reasonCode()) && first.authorisationRef() == null;
    }

    /**
     * Whether the payee of a plan's first payment is new, by the same rule as :authorise: only a saved payee with a confirmed payment, a
     * biller or the customer's own account is not. When customer cannot be asked the caller repeats, it is not a refusal.
     */
    private boolean paysNewPayee(PaymentOrderV2 first) {
        if (blank(first.payeeId())) {
            return payeeCheck(first) != PayeeCheck.NOT_APPLICABLE && !paysOwnAccount(first);
        }
        try {
            return payees.find(first.tenantId(), first.partyId(), first.payeeId())
                    .filter(p -> first.partyId().equals(p.partyId()) && creditorIs(first, p) && !p.newPayee()).isEmpty() && !paysOwnAccount(first);
        } catch (PayeeRegistry.Unavailable e) {
            throw ProblemException.unavailable("PAYEE_CHECK_UNAVAILABLE", "The payee could not be checked, so nothing was made. Repeat the call.");
        }
    }

    /**
     * An occurrence is announced for one day; the order must be for that day, so a caller cannot move it. The day is the plan's own
     * date for that occurrence after the calendar, never the request's word. An occurrence that was not announced (a skipped one among
     * them), was reported as missed or is past the catch-up days is refused.
     */
    private LocalDate occurrenceDate(Create c, StandingInstruction plan, LocalDate today) {
        int n = c.schedule().occurrence();
        if (scheduling.instructions().reportedMissed(c.tenantId(), plan.instructionId(), n)) {
            // The customer was told that nothing was sent and may have paid another way: that word is final (#740).
            throw ProblemException.unprocessable("OCCURRENCE_REPORTED_MISSED", "Payment was reported as missed",
                    "This payment was reported as missed, so it is not made any more.");
        }
        LocalDate expected = scheduling.announced().find(plan, n, today)
                .filter(StandingInstructionUseCase.LastDue::payable).orElseThrow(OrderV2Service::occurrenceMismatch).executionDate();
        if (!expected.equals(c.requestedExecutionDate())) {
            throw occurrenceMismatch();
        }
        return expected;
    }

    /**
     * The name of an account at this bank is the holder's full name, which the customer only saw masked (#744): it is marked, so every read
     * of the order or its plan masks it. The mark is the service's own; one in the request is dropped.
     */
    private Map<String, Object> accountCreditor(Map<String, Object> creditor) {
        Map<String, Object> stored = new LinkedHashMap<>(creditor);
        stored.remove(NAME_FROM_BANK);
        if (stored.get("name") != null && lookups.ownBank(stored.get("bankCode"))) {
            stored.put(NAME_FROM_BANK, true);
        }
        return stored;
    }

    /** In a stored ACCOUNT creditor: the name is the bank's own record, not what the customer typed. */
    public static final String NAME_FROM_BANK = "nameFromBank";

    /** The order of an occurrence pays what the plan says: the same type, account, amount and creditor. */
    private void requireSamePlan(StandingInstruction plan, Create c, Map<String, Object> creditor) {
        boolean same = plan.paymentType().equals(c.paymentType()) && plan.debtorAccountId().equals(c.debtorAccountId())
                && plan.amount().equals(c.amount()) && sameCreditor(plan.creditor(), creditor);
        if (!same) {
            throw occurrenceMismatch();
        }
    }

    private static boolean sameCreditor(Map<String, Object> plan, Map<String, Object> order) {
        if (!java.util.Objects.equals(plan.get("kind"), order.get("kind"))) {
            return false;
        }
        List<String> fields = "BILLER".equals(plan.get("kind")) ? List.of("billerCode", "billReferenceKey")
                : List.of("accountNumber", "bankCode");
        return fields.stream().allMatch(f -> java.util.Objects.equals(plan.get(f), order.get(f)));
    }

    /** One neutral answer for every way an occurrence order can differ from its plan; it names neither the plan nor the field. */
    private static ProblemException occurrenceMismatch() {
        return ProblemException.unprocessable("OCCURRENCE_MISMATCH", "Order does not match",
                "This order does not match the repeating payment it was made for.");
    }

    /**
     * The day a dated order runs. The type's profile setting decides whether a date is allowed at all (D-089); a date that is not a
     * working day moves to the next one (D-111). An order with no date, or dated today, runs now.
     */
    private LocalDate executionDate(Create c, LocalDate today) {
        LocalDate date = c.requestedExecutionDate();
        String mode = scheduling.modeOf(c.paymentType());
        boolean recurring = c.schedule() != null && c.schedule().recurrence() != null;
        if (c.schedule() != null && c.schedule().standingInstructionId() != null) {
            throw scheduleNotAllowed();
        }
        if (recurring && !"RECURRING".equals(mode)) {
            throw scheduleNotAllowed();
        }
        if (recurring && date == null) {
            throw ProblemException.validation("requestedExecutionDate", "is required when schedule.recurrence is set");
        }
        if (recurring && !c.schedule().recurrence().exists(date, 1)) { // the end date is before the first payment (#740)
            throw ProblemException.validation("schedule.recurrence.endDate", "must not be before the first payment");
        }
        if (date == null) {
            return null;
        }
        if ("NONE".equals(mode)) {
            if (date.isAfter(today)) {
                throw scheduleNotAllowed();
            }
            return date; // a date that is not in the future changes nothing: the order runs now, as it always did
        }
        if (date.isBefore(today)) {
            throw ProblemException.unprocessable("EXECUTION_DATE_IN_PAST", "Date has passed", "The date to pay on has already passed.");
        }
        if (date.isAfter(today.plusDays(scheduling.maxDaysAhead()))) {
            throw ProblemException.unprocessable("EXECUTION_DATE_TOO_FAR", "Date is too far ahead",
                    "A payment can be dated at most " + scheduling.maxDaysAhead() + " days ahead.");
        }
        BusinessCalendar.Rule rule = recurring ? c.schedule().recurrence().rule() : BusinessCalendar.Rule.FOLLOWING;
        return scheduling.calendar().roll(date, rule);
    }

    private static ProblemException scheduleNotAllowed() {
        return ProblemException.unprocessable("SCHEDULE_NOT_ALLOWED", "Not available for this payment",
                "This payment type cannot be scheduled this way.");
    }

    /** The plan an occurrence order belongs to, checked for the order's own customer; null when it names none. {@code lock} needs a transaction. */
    private StandingInstruction occurrenceOf(Create c, boolean lock) {
        Schedule sch = c.schedule();
        if (sch == null || sch.standingInstructionId() == null) {
            return null;
        }
        if (!scheduling.on() || sch.occurrence() == null || sch.occurrence() < 2 || sch.recurrence() != null) {
            throw ProblemException.validation("schedule", "names a standing instruction and its occurrence number, from 2, and no recurrence");
        }
        var plans = scheduling.instructions();
        StandingInstruction si = (lock ? plans.findForUpdate(c.tenantId(), sch.standingInstructionId())
                : plans.find(c.tenantId(), sch.standingInstructionId()))
                .filter(i -> i.partyId().equals(c.partyId()))
                .orElseThrow(() -> ProblemException.notFound("STANDING_INSTRUCTION_NOT_FOUND", "Standing instruction not found."));
        if (si.status() == StandingInstruction.Status.STOPPED) {
            throw ProblemException.unprocessable("STANDING_INSTRUCTION_STOPPED", "Plan has stopped", "This repeating payment was stopped.");
        }
        return si;
    }

    /** This order is the first occurrence of a new plan; the plan keeps the first date as the customer gave it (D-111). */
    private Schedule startInstruction(Create c, PaymentOrderV2 first, Instant now) {
        Recurrence r = c.schedule().recurrence();
        String id = scheduling.instructionIds().get();
        StandingInstruction plan = StandingInstruction.start(c.tenantId(), id, c.partyId(), c.paymentType(), c.debtorAccountId(),
                c.amount(), first.creditor(), c.remittance(), c.creditorReference(), r, c.requestedExecutionDate(),
                scheduling.calendar(), now);
        scheduling.instructions().insert(plan, "customer:" + c.partyId());
        scheduling.instructions().linkOrder(c.tenantId(), id, 1, c.paymentId(), now);
        events.standingInstructionChanged("payments.standing-instruction.created.v1", c.tenantId(), id, c.correlationId(),
                StandingInstructionEvents.data(first.status() == OrderStateV2.SCHEDULED ? plan.waitingForFirst(first.requestedExecutionDate())
                        : plan, null));
        return new Schedule(r, id, 1);
    }

    /**
     * A new order is refused while the payment type is switched off, the customer froze payments or an operator blocked the
     * customer (#305). Of the orders that exist, only a released one is asked about again, just before it is sent (#701). The answer
     * fails closed: when the controls cannot be read, no order is made and the caller is told to try again.
     */
    private void refuseWhenStopped(Create c) {
        Optional<ControlGate.Refusal> refusal;
        try {
            refusal = gate.refusal(c.tenantId(), c.partyId(), c.paymentType());
        } catch (RuntimeException e) {
            LOG.warn("order {} not created: the payment controls could not be read ({})", c.paymentId(), e.toString());
            throw ProblemException.unavailable("PAYMENT_CONTROLS_UNAVAILABLE",
                    "The payment controls could not be read, so nothing was created. Repeat the call.");
        }
        if (refusal.isPresent()) {
            throw ProblemException.unprocessable(refusal.get().code(), "Payment refused", refusal.get().message());
        }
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
        Object payload = c.creditor().get("qrPayload");
        if ((payload != null && !lookups.qrMatches(lookup, payload.toString()))
                || (payload == null && lookup.qr() != null)
                || (lookup.method() != null && method != null && !lookup.method().equals(method.toString().trim()))
                || (value != null && !lookup.proxyValue().equals(value.toString().trim()))) {
            throw new ProxyLookupMismatch();
        }
        requireProxyKind(c.paymentType(), lookup);
        requireQrFacts(lookup, c);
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

    /**
     * The kind of name check must be one the payment type takes (#695): the method of the stored lookup (never one the request
     * names, so a recorded lookup with none is refused), and for a scanned QR also the method that resolved it. A type with no list takes
     * none. The refusal text is fixed, so it names no number or name.
     */
    private void requireProxyKind(String paymentType, ProxyLookup lookup) {
        boolean ok = lookup.method() != null && policy.takesProxyMethod(paymentType, lookup.method())
                && (lookup.qr() == null || policy.takesProxyMethod(paymentType, lookup.qr().resolvedMethod()));
        if (!ok) {
            throw ProblemException.unprocessable("PROXY_KIND_NOT_ALLOWED", "Payee kind not allowed",
                    "This payment type does not take this kind of PayNow payee.");
        }
    }

    /**
     * A BILLER creditor is the biller of the directory, never an account the client named (#310): the code must be an active biller and
     * the customer's reference must fit its format and check digit, the same check the screen makes before it asks. The biller's own
     * settlement account and bank are read here and kept on the order, so submission needs no call to the processor. One refusal covers a
     * wrong format and a wrong check digit.
     */
    private Map<String, Object> billerCreditor(Create c) {
        Object code = c.creditor().get("billerCode");
        Object reference = c.creditor().get("billReference");
        if (blank(code)) {
            throw ProblemException.validation("creditor.billerCode", "is required for a BILLER creditor");
        }
        if (blank(reference)) {
            throw ProblemException.validation("creditor.billReference", "is required for a BILLER creditor");
        }
        Biller biller = c.biller(); // resolved before the transaction (resolve); never read from the processor here
        if (biller == null) {
            throw new IllegalStateException("the biller of order " + c.paymentId() + " was not resolved before the transaction");
        }
        if (!biller.accepts(reference.toString())) {
            throw BillerService.referenceInvalid();
        }
        // The reference may be a card number: only a sealed copy (dropped when the order ends), the masked form and a keyed
        // blind index are kept, never the clear value.
        String clear = reference.toString().trim();
        Map<String, Object> stored = new LinkedHashMap<>();
        stored.put("kind", "BILLER");
        stored.put("billerCode", biller.billerCode());
        stored.put("billerKind", biller.kind());
        stored.put("billReference", BillReferenceProtector.mask(clear));
        stored.put("billReferenceEnc", references.seal(c.tenantId(), clear));
        stored.put("billReferenceKey", references.blindIndex(c.tenantId(), clear));
        stored.put("name", biller.billerName());
        stored.put("settlementMode", biller.settlementMode().name());
        stored.put("settlementAccountId", biller.settlementAccountId());
        stored.put("settlementBankCode", biller.settlementBankCode());
        return stored;
    }

    /** What a scanned QR fixed binds the order: another amount or reference is refused, and nothing says which was expected. */
    private static void requireQrFacts(ProxyLookup lookup, Create c) {
        QrFacts qr = lookup.qr();
        if (qr == null) {
            return;
        }
        if (qr.amount() != null && !qr.amount().equals(c.amount())) {
            throw new QrAmountMismatch();
        }
        if (qr.reference() != null && !qr.reference().equals(c.creditorReference() == null ? null : c.creditorReference().trim())) {
            throw new QrReferenceMismatch();
        }
    }

    @Override
    public View get(String tenantId, String paymentId) {
        PaymentOrderV2 o = load(tenantId, paymentId);
        View v = view(o);
        return scheduling.on() ? new View(o, v.projectedDailyTotal(), scheduling.instructions().linkOf(tenantId, paymentId).orElse(null)) : v;
    }

    @Override
    public View cancel(String tenantId, String paymentId, String partyId, String correlationId) {
        PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
        if (!order.partyId().equals(partyId)) {
            throw notFound(paymentId); // another customer's order looks like no order
        }
        if (order.status() == OrderStateV2.REJECTED && CANCELLED_BY_CUSTOMER.equals(order.reasonCode())) {
            return view(order); // cancelling a cancelled order is the answer the first cancel gave, with no second event
        }
        if (order.status() != OrderStateV2.SCHEDULED) {
            throw conflict("Order " + paymentId + " is " + order.status() + ", not SCHEDULED.");
        }
        Instant now = clock.instant();
        PaymentOrderV2 cancelled = commit(apply(order, o -> o.cancelled(CANCELLED_BY_CUSTOMER, now)), correlationId);
        PlanAlerts alerts = planAlerts.get();
        if (alerts != null) {
            alerts.cancelled(cancelled, correlationId);
        }
        return view(cancelled);
    }

    @Override
    public Optional<PaymentOrderV2> waiting(String tenantId, String instructionId, boolean lock) {
        return scheduling.instructions().orderOf(tenantId, instructionId, 1)
                .flatMap(id -> lock ? store.findForUpdate(tenantId, id) : store.find(tenantId, id))
                .filter(o -> o.waitsForItsDay(businessZone));
    }

    @Override
    public boolean waitsForConfirmation(String tenantId, String instructionId) {
        return scheduling.instructions().orderOf(tenantId, instructionId, 1).flatMap(id -> store.find(tenantId, id))
                .filter(o -> o.status() == OrderStateV2.PENDING_AUTH).isPresent();
    }

    @Override
    public void end(PaymentOrderV2 first, String correlationId) {
        Instant now = clock.instant();
        // An order that waits for a confirmation has one way to end without it, and the Process layer already knows that end.
        commit(apply(first, o -> o.status() == OrderStateV2.PENDING_AUTH ? o.expired(now) : o.cancelled(CANCELLED_BY_CUSTOMER, now)),
                correlationId);
    }

    @Override
    public void changeAmount(PaymentOrderV2 first, Money amount, CustomerStepUp.Consumed proof) {
        PaymentOrderV2 changed = first.withAmount(amount, clock.instant());
        store.updateAmount(proof == null ? changed : changed.approvedWith(proof.authorisationRef(), proof.authMethod(), proof.verifiedAt()));
    }

    @Override
    public int activateDue(int batch) {
        LocalDate today = clock.instant().atZone(businessZone).toLocalDate();
        return tx.inTransaction(() -> {
            int started = 0;
            for (PaymentOrderV2 o : store.claimScheduledDue(today, batch)) {
                Instant now = clock.instant();
                commit(apply(o, x -> x.activated(now)), null);
                started++;
            }
            return started;
        });
    }

    @Override
    public Page page(String tenantId, String partyId, List<OrderStateV2> states, String cursor, int limit) {
        List<PaymentOrderV2> rows = store.page(tenantId, partyId, states == null ? List.of() : states, cursor, limit);
        boolean more = rows.size() > limit;
        List<PaymentOrderV2> data = more ? rows.subList(0, limit) : rows;
        String next = more ? cursorOf(data.getLast()) : null;
        return new Page(data.stream().map(o -> new View(o, null)).toList(), next);
    }

    @Override
    public Page scheduledOneOffs(String tenantId, String partyId, String cursor, int limit) {
        List<PaymentOrderV2> rows = store.pageScheduledOneOffs(tenantId, partyId, cursor, limit);
        boolean more = rows.size() > limit;
        List<PaymentOrderV2> data = more ? rows.subList(0, limit) : rows;
        String next = more ? data.getLast().requestedExecutionDate() + "|" + data.getLast().paymentId() : null;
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
            case ACTIVATE -> o -> o.activated(now);
            case VALIDATE, CLEAR_REVIEW -> o -> o.validated(t.creditorDisplayName(), now);
            case HOLD_FOR_REVIEW -> o -> o.move(OrderStateV2.PENDING_REVIEW, "payments.order.screening-hold.v2", now);
            case BLOCK, REFUSE_HELD -> o -> o.blocked(t.reasonCode(), now);
            case REQUEST_AUTHORISATION -> o -> o.awaitingCustomer(t.limitReservationId(), now);
            case EXPIRE -> o -> o.expired(now);
            case REJECT -> o -> o.rejected(t.reasonCode(), t.reasonMessage(), now);
        };
        boolean held = order.status() == OrderStateV2.PENDING_REVIEW;
        boolean decided = t.step() == Step.CLEAR_REVIEW || t.step() == Step.REFUSE_HELD;
        if ((decided || t.onlyIfHeld()) && !held) {
            throw conflict("Order " + paymentId + " is " + order.status() + ", not PENDING_REVIEW.");
        }
        if (decided || held && t.step() == Step.BLOCK) {
            var times = holdTimes.get();
            // Without the hold times nothing can say whether the hold has ended, so no step is taken.
            if (times == null) {
                throw conflict("The hold of order " + paymentId + " cannot be read.");
            }
            // Before the end two people decide, from the end on nobody does and the hold can only be closed (D-148, D-149).
            boolean ended = times.ended(tenantId, paymentId, order.updatedAt());
            if (decided == ended) {
                throw conflict("The hold of order " + paymentId + (ended ? " has ended." : " has not ended."));
            }
        }
        if (t.step() == Step.VALIDATE && order.status() != OrderStateV2.INITIATED) {
            throw conflict("Order " + paymentId + " is " + order.status() + ", not INITIATED.");
        }
        if (t.step() == Step.REQUEST_AUTHORISATION && order.status() == OrderStateV2.SCHEDULED
                && !order.requestedExecutionDate().isAfter(now.atZone(businessZone).toLocalDate())) {
            // Its day has come: it is activated and checked first, and then asked like a payment made now.
            throw conflict("The day of order " + paymentId + " has come.");
        }
        if (t.step() == Step.REQUEST_AUTHORISATION && t.limitReservationId() != null) {
            Change asked = apply(order, step); // the state is checked first, so a wrong state is not hidden behind the limit
            try {
                limits.pinWhileWaiting(tenantId, t.limitReservationId(), paymentId, order.partyId());
            } catch (LimitReservationLapsed e) {
                throw conflict(e.getMessage());
            }
            return view(commitOne(asked, correlationId, false));
        }
        // No channel transition settles or returns an order, so the return hooks of commit() have nothing to do here.
        PaymentOrderV2 moved = commitOne(apply(order, step), correlationId, t.waitsForDecision());
        if (neverApproved(moved)) {
            stopUnconfirmedPlan(moved, order.status(), now, correlationId);
        }
        return view(moved);
    }

    /** Nobody could approve the first payment of a plan, so nobody approved the plan: it stops with the payment (D-122). */
    private void stopUnconfirmedPlan(PaymentOrderV2 ended, OrderStateV2 previous, Instant now, String correlationId) {
        if (!scheduling.on()) {
            return;
        }
        String tenantId = ended.tenantId();
        scheduling.instructions().linkOf(tenantId, ended.paymentId()).filter(l -> l.occurrence() == 1)
                .flatMap(l -> scheduling.instructions().findForUpdate(tenantId, l.standingInstructionId()))
                .filter(StandingInstruction::active).ifPresent(plan -> {
                    PlanAlerts alerts = planAlerts.get();
                    if (alerts != null) {
                        alerts.notSetUp(plan, ended, previous, correlationId);
                    }
                    StandingInstruction stopped = plan.stopped(now);
                    scheduling.instructions().update(stopped, "STOPPED", "system:payments", PLAN_NOT_CONFIRMED, now);
                    scheduling.instructions().purgeReference(tenantId, plan.instructionId());
                    events.standingInstructionChanged("payments.standing-instruction.stopped.v1", tenantId, plan.instructionId(), correlationId,
                            StandingInstructionEvents.data(stopped, Map.of("reason", PLAN_NOT_CONFIRMED, "customerAlert",
                                    StandingInstructionService.MANDATORY_ALERT)));
                });
    }

    private static final String PLAN_NOT_CONFIRMED = "NOT_CONFIRMED";
    /** The code the payment process rejects with while a new device is in its cooling-off. */
    private static final String DEVICE_TOO_NEW = "COOLING_OFF_ACTIVE";

    @Override
    public Optional<Instant> rateEndsAt(PaymentOrderV2 order) {
        return "OVERSEAS".equals(order.creditorKind()) ? overseas().quoteExpiry(order) : Optional.empty();
    }

    // ---- signing with the customer's step-up (#381) -----------------------------------------------------------------

    @Override
    public View sign(String tenantId, String paymentId, String stepUpToken, String key, String correlationId) {
        PaymentOrderV2 order = load(tenantId, paymentId);
        if (order.status() != OrderStateV2.PENDING_AUTH) {
            // Checked before iam is called, so a token is never spent on an order that cannot be signed.
            throw conflict("Order " + paymentId + " is " + order.status() + ", not PENDING_AUTH.");
        }
        if ("OVERSEAS".equals(order.creditorKind()) && !overseas().bindingKeyHeld(order)) {
            // An overseas order is bound to a keyed digest. A key that is gone, or an order that holds no digest, is never replaced by a
            // plain account binding: nothing is signed, and the token is not spent.
            LOG.warn("order {} not signed: its creditor binding cannot be checked", paymentId);
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The customer's step-up could not be checked; nothing was signed. Repeat the call with the same key.");
        }
        CustomerStepUp.Outcome outcome;
        try {
            outcome = stepUp.consume(tenantId, order.partyId(), SignBinding.consumeKey(tenantId, paymentId, key), stepUpToken,
                    orderSignAction, SignBinding.of(order));
        } catch (CustomerStepUp.Unavailable e) {
            LOG.warn("order {} not signed: iam step-up unavailable ({})", paymentId, e.getMessage());
            throw ProblemException.unavailable("STEP_UP_UNAVAILABLE",
                    "The customer's step-up could not be checked; nothing was signed. Repeat the call with the same key.");
        }
        CustomerStepUp.Consumed used = switch (outcome) {
            case CustomerStepUp.Consumed c -> c;
            case CustomerStepUp.Refused r -> {
                LOG.info("order {} not signed: iam refused the step-up ({})", paymentId, r.code());
                throw stepUpInvalid();
            }
        };
        try {
            return signLocked(tenantId, paymentId, used, correlationId);
        } catch (RuntimeException e) {
            auditSpentUnsigned(order, used, e);
            throw e;
        }
    }

    /** The step-up is spent at iam; leave a trace, outside the failed transaction, that the order was not signed (#381 N1). */
    private void auditSpentUnsigned(PaymentOrderV2 order, CustomerStepUp.Consumed used, RuntimeException cause) {
        LOG.warn("order {} not signed: step-up {} was spent at iam ({})", order.paymentId(), used.authorisationRef(), cause.getMessage());
        try {
            tx.inTransaction(() -> {
                store.auditStepUpSpentUnsigned(order.tenantId(), "aud_" + com.horus.bap.commons.web.Ulid.next(), order.paymentId(),
                        order.partyId(), used.authorisationRef(), cause.getClass().getSimpleName(), clock.instant());
                return null;
            });
        } catch (RuntimeException auditFailure) {
            LOG.error("order {}: could not audit the spent step-up {}", order.paymentId(), used.authorisationRef(), auditFailure);
        }
    }

    private View signLocked(String tenantId, String paymentId, CustomerStepUp.Consumed used, String correlationId) {
        return tx.inTransaction(() -> {
            PaymentOrderV2 current = loadForUpdate(tenantId, paymentId);
            if (current.status() != OrderStateV2.PENDING_AUTH) {
                throw conflict("Order " + paymentId + " is " + current.status() + ", not PENDING_AUTH.");
            }
            Instant now = clock.instant();
            if (!store.firstUseOfStepUp(tenantId, used.authorisationRef(), paymentId, now)) {
                LOG.warn("order {} not signed: step-up {} was already used", paymentId, used.authorisationRef());
                throw stepUpInvalid();
            }
            return view(commit(apply(current, o -> o.signed(used.authorisationRef(), used.authMethod(), used.verifiedAt(), businessZone, now)),
                    correlationId));
        });
    }

    /**
     * Once a payment signed with step-up was handed to the hub, tells customer, so the next payment to the same payee needs no step-up. A
     * payment the bank refuses in its own checks never gets here and leaves the payee new. Outside any transaction, and it never fails the
     * payment, which is already sent: if customer cannot be reached the payee stays new and the next payment asks for step-up again.
     */
    private void rememberFirstPayment(PaymentOrderV2 order) {
        if (order.authorisationRef() == null || blank(order.payeeId())) {
            return;
        }
        try {
            if (payeeCheck(order) != PayeeCheck.FIRST_PAYMENT) {
                return;
            }
            payees.recordFirstPayment(order.tenantId(), order.partyId(), order.payeeId(), "first-payment:" + order.paymentId());
        } catch (RuntimeException e) {
            LOG.warn("order {}: payee {} stays new, customer did not record the first payment ({})", order.paymentId(),
                    order.payeeId(), e.getClass().getSimpleName());
        }
    }

    /** What the customer record says about the payee an order names (ADR-0009). The client's {@code payeeId} is only a claim. */
    enum PayeeCheck {
        /** A biller from the bank's list, with no saved payee: the amount floors and the rule set decide. */
        NOT_APPLICABLE,
        /** An account, a PayNow number, a QR code or an account abroad that is not a saved payee: new every time. */
        NOT_SAVED,
        /** The payee is the party's, its destination is the order's creditor, and no payment to it was signed yet. */
        FIRST_PAYMENT,
        /** Unknown, another party's, not the order's creditor, or customer cannot be asked: treated as a first payment, never as known. */
        UNVERIFIED,
        /** The payee is the party's, matches the creditor, and an earlier payment to it was signed with step-up. */
        ESTABLISHED
    }

    PayeeCheck payeeCheck(PaymentOrderV2 order) {
        if (order.payeeId() == null || order.payeeId().isBlank()) {
            return "BILLER".equals(order.creditorKind()) ? PayeeCheck.NOT_APPLICABLE : PayeeCheck.NOT_SAVED;
        }
        try {
            return payees.find(order.tenantId(), order.partyId(), order.payeeId())
                    .filter(p -> order.partyId().equals(p.partyId()) && creditorIs(order, p))
                    .map(p -> p.newPayee() ? PayeeCheck.FIRST_PAYMENT : PayeeCheck.ESTABLISHED)
                    .orElse(PayeeCheck.UNVERIFIED);
        } catch (PayeeRegistry.Unavailable e) {
            LOG.warn("order {}: payee {} not checked, customer unavailable ({}); treated as a first payment", order.paymentId(),
                    order.payeeId(), e.getMessage());
            return PayeeCheck.UNVERIFIED;
        }
    }

    /** The order's creditor is the destination saved in the payee: the account number and bank, or the proxy value of its lookup. */
    private boolean creditorIs(PaymentOrderV2 order, PayeeRegistry.PayeeRecord p) {
        String kind = order.creditorKind();
        if ("ACCOUNT".equals(kind)) {
            return p.proxyValue() == null && p.accountId() != null && p.accountId().equals(order.creditorField("accountNumber"))
                    && java.util.Objects.equals(blankToNull(p.bankCode()) == null ? null : p.bankCode().toUpperCase(java.util.Locale.ROOT),
                    blankToNull(order.creditorField("bankCode")) == null ? null : order.creditorField("bankCode").toUpperCase(java.util.Locale.ROOT));
        }
        if ("PROXY".equals(kind) && p.proxyValue() != null && lookups != null) {
            String lookupId = order.creditorField("proxyLookupId");
            if (lookupId == null) {
                return false;
            }
            var lookup = lookups.get(order.tenantId(), lookupId);
            return lookup.qr() == null && p.proxyValue().equals(lookup.proxyValue()); // a QR code is new each time, whoever it names
        }
        return false;
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v;
    }

    private static ProblemException stepUpInvalid() {
        return ProblemException.unprocessable("STEP_UP_INVALID", "Step-up not accepted",
                "The customer's step-up does not sign this order. Ask the customer to confirm again.");
    }

    @Override
    public View authorise(String tenantId, String paymentId, String limitReservationId, String holdReference, String correlationId) {
        // Asked before any lock is taken: customer is a network call (ADR-0010: no I/O under a database lock).
        boolean firstPayee = firstPaymentSignatureDue(load(tenantId, paymentId));
        String hold = holdReference;
        if (policy.holdsAtChannel() && hold == null) {
            PaymentOrderV2 current = load(tenantId, paymentId);
            if (current.status() == OrderStateV2.AUTHORISED) {
                return view(current);
            }
            if (current.status() != OrderStateV2.VALIDATED) {
                throw conflict("Order " + paymentId + " is " + current.status() + " and cannot be authorised.");
            }
            requireSignatureWhenDue(current, firstPayee);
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
            requireSignatureWhenDue(order, firstPayee);
            return view(commit(apply(order, o -> o.authorised(limitReservationId, finalHold, clock.instant())), correlationId));
        });
    }

    /**
     * #381 S2: payments, the acting service under ADR-0010, does not take the orchestrator's word that step-up was not needed.
     * From the payment type's configured floor, an order without the customer's signed step-up is refused, so a caller that
     * skips {@code :request-authorisation} cannot authorise it. The same holds from the first cent for a payee that is not known: one the
     * customer has saved and already confirmed a payment to. Scam hints below the floor stay with the orchestrator's rule set.
     */
    private boolean firstPaymentSignatureDue(PaymentOrderV2 order) {
        if (order.authorisationRef() != null || order.status() != OrderStateV2.VALIDATED) {
            return false;
        }
        PayeeCheck check = payeeCheck(order);
        boolean known = check == PayeeCheck.ESTABLISHED || check == PayeeCheck.NOT_APPLICABLE;
        return !known && !paysOwnAccount(order) && !laterPaymentOfApprovedPlan(order);
    }

    /**
     * The core names the paying customer as the owner of both accounts at this bank, the credited and the debited one. The payment type and
     * the debited account are only the caller's word.
     */
    private boolean paysOwnAccount(PaymentOrderV2 order) {
        CoreAccounts core = accounts;
        String account = order.creditorField("accountNumber");
        if (core == null || !"ACCOUNT".equals(order.creditorKind()) || blank(account) || !blank(order.creditorField("bankCode"))) {
            return false;
        }
        try {
            return ownedByPayer(core, order, account) && ownedByPayer(core, order, order.debtorAccountId());
        } catch (CoreAccounts.CoreUnavailable e) {
            LOG.warn("order {} not authorised: the owner of the accounts could not be read ({})", order.paymentId(), e.getMessage());
            throw ProblemException.unavailable("CORE_UNAVAILABLE", "The account could not be checked. Repeat the call.");
        }
    }

    private static boolean ownedByPayer(CoreAccounts core, PaymentOrderV2 order, String account) {
        return !blank(account) && core.facts(order.tenantId(), account)
                .filter(f -> !blank(f.partyId()) && f.partyId().equals(order.partyId())).isPresent();
    }

    /**
     * A later payment of a plan that has its approval, by the same answer that creation gave (D-122): the approval was given when the plan was
     * made, or none was needed. Creation held the order to the plan's account, creditor and amount.
     */
    private boolean laterPaymentOfApprovedPlan(PaymentOrderV2 order) {
        if (!scheduling.on()) {
            return false;
        }
        var plans = scheduling.instructions();
        return plans.linkOf(order.tenantId(), order.paymentId())
                .filter(link -> link.occurrence() != null && link.occurrence() > 1)
                .flatMap(link -> plans.find(order.tenantId(), link.standingInstructionId()))
                .filter(plan -> order.partyId().equals(plan.partyId()) && !approvalOf(plan).missing()).isPresent();
    }

    private void requireSignatureWhenDue(PaymentOrderV2 order, boolean firstPaymentToPayee) {
        if (order.authorisationRef() == null && order.status() == OrderStateV2.VALIDATED
                && (firstPaymentToPayee || policy.signatureRequired(order.paymentType(), order.amount()))) {
            LOG.warn("order {} not authorised: {} {} needs the customer's signed step-up", order.paymentId(), order.paymentType(),
                    order.amount().currency().getCurrencyCode());
            throw new ProblemException(409, "CONTROL_OUTCOME_MISSING", "Control outcome missing",
                    "Order " + order.paymentId() + " needs the customer's signed step-up before it is authorised.",
                    List.of(new ProblemBody.Violation("STEP_UP", "CONTROL_OUTCOME_MISSING",
                            "sign the order with the customer's step-up (:request-authorisation, then :sign)")));
        }
    }

    // ---- hub ---------------------------------------------------------------------------------------------------------

    @Override
    public View submitToHub(String tenantId, String paymentId, String key, String correlationId) {
        NameCheckRenewal renewal = nameCheckRenewal;
        Optional<NameCheckRenewal.Asked> asked = renewal == null ? Optional.empty() : renewal.ask(load(tenantId, paymentId));
        boolean payeeGone = asked.isEmpty() && payeeAbroadGone(tenantId, paymentId);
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
                next = order.submitting(key, level, validUntil(order, level, now), now);
            } catch (IllegalTransition e) {
                throw conflict(e.getMessage());
            }
            Optional<String> lapsed = "OVERSEAS".equals(order.creditorKind()) ? overseas().refusalBeforeSubmit(order, now) : Optional.empty();
            if (lapsed.isPresent()) {
                // The rate lapsed while the customer confirmed: nothing is sent, the order ends and gives back its limit and hold.
                String code = lapsed.get();
                return new Claim(commit(next.refusedByHub(code, "FX_QUOTE_EXPIRED".equals(code)
                        ? "The rate expired before the payment was sent. Nothing was sent. Ask for a new rate."
                        : "The payment has no firm rate. Nothing was sent.", null, null, now), correlationId), null);
            }
            if ("OVERSEAS".equals(order.creditorKind()) && proxied(order) && (payeeGone || usableLookup(order).isEmpty())) {
                // The name check can no longer carry this payment and nothing renews it: the order ends here instead of waiting for ever.
                return new Claim(commit(next.refusedByHub(NameCheckRenewal.REFUSED_CODE, NameCheckRenewal.REFUSED_TEXT, null, null, now),
                        correlationId), null);
            }
            if (asked.isEmpty() && renewal != null && renewal.due(order)) {
                throw conflict("Order " + paymentId + " changed while it was being sent; nothing was sent.");
            }
            // The hub was asked for some seconds: a stop set meanwhile is read here, before the order counts as sent.
            NameCheckRenewal.Reason refusal = asked.map(a -> stoppedNow(order) ? a.stopped() : a)
                    .flatMap(a -> renewal.settle(order, key, a, now)).orElse(null);
            if (refusal != null) {
                return new Claim(commit(next.refusedByHub(NameCheckRenewal.REFUSED_CODE, NameCheckRenewal.REFUSED_TEXT, null, null, now),
                        correlationId), null, refusal);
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
        asked.ifPresent(a -> renewal.report(claim.order(), a, claim.nameCheckRefusal()));
        if (claim.route() == null) {
            return get(tenantId, paymentId); // refused before the hub: the order is already FAILED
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
        rememberFirstPayment(claim.order());
        return result;
    }

    /**
     * Asks the hub again who is behind the PayNow link, as {@link #recheckProxyPayee} does. For a payment abroad a changed payee answers true,
     * so the caller ends the order; every other order keeps the 409.
     */
    private boolean payeeAbroadGone(String tenantId, String paymentId) {
        try {
            recheckProxyPayee(tenantId, paymentId);
            return false;
        } catch (ProblemException e) {
            if ("PROXY_LOOKUP_MISMATCH".equals(e.code()) && "OVERSEAS".equals(load(tenantId, paymentId).creditorKind())) {
                return true;
            }
            throw e;
        }
    }

    /** The order's name check while it may still route a payment: confirmed and not past its end. */
    private Optional<ProxyLookup> usableLookup(PaymentOrderV2 o) {
        try {
            return Optional.of(lookups.get(o.tenantId(), o.creditorField("proxyLookupId")))
                    .filter(l -> l.status() == ProxyLookupStatus.CONFIRMED && clock.instant().isBefore(l.expiresAt()));
        } catch (ProxyLookupNotFound e) {
            return Optional.empty();
        }
    }

    /** Whether a kill switch, a freeze or an operator block stops this order now. Fails closed: controls that cannot be read send nothing. */
    private boolean stoppedNow(PaymentOrderV2 order) {
        try {
            return gate.refusal(order.tenantId(), order.partyId(), order.paymentType()).isPresent();
        } catch (RuntimeException e) {
            LOG.warn("order {} not sent: the payment controls could not be read ({})", order.paymentId(), e.toString());
            throw ProblemException.unavailable("PAYMENT_CONTROLS_UNAVAILABLE",
                    "The payment controls could not be read, so nothing was sent. Repeat the call.");
        }
    }

    /**
     * #384: a PROXY order routes by the hub's own lookup reference, which stays good for the lookup's lifetime and pays the account it was
     * resolved to, also when the proxy moved since (hub contract 1.5.0). The customer meant the proxy's owner, so where the payment type
     * needs a name check, ask the hub once more before claiming the order (at most {@code maxRechecksPerOrder} times per order, then 409
     * without a hub call), outside any transaction, and refuse with 409 PROXY_LOOKUP_MISMATCH when the masked name differs from the
     * confirmed one or the proxy no longer resolves. Nothing is sent. A released order is renewed instead ({@link NameCheckRenewal}). The
     * call is bound to an order
     * the customer already confirmed, so it is not counted in the party's lookup budget (#364). An order already claimed
     * (a repeat of the same submit) skips the check.
     */
    private void recheckProxyPayee(String tenantId, String paymentId) {
        PaymentOrderV2 order = load(tenantId, paymentId);
        if (!proxied(order) || !policy.nameCheckRequired(order.paymentType())
                || order.status() != OrderStateV2.AUTHORISED || order.submission() != null) {
            return;
        }
        ProxyLookup l;
        try {
            l = lookups.get(tenantId, order.creditorField("proxyLookupId"));
        } catch (ProxyLookupNotFound e) {
            return; // route() answers this case
        }
        if (l.hubLookupId() == null || l.payeeNameMasked() == null || l.proxyType() == null) {
            return; // record mode: the order routes by a stored account, not by the hub's reference
        }
        if (!lookups.spendRecheck(tenantId, paymentId)) {
            // Past the cap the hub is not asked again: an authorised order cannot be used to burn the hub's quota.
            throw ProblemException.conflict("PROXY_LOOKUP_MISMATCH", RECHECK_LIMIT_DETAIL);
        }
        PaymentHub.ProxyAnswer answer;
        try {
            answer = hub.lookupProxy(tenantId, l.proxyType(), l.proxyValue());
        } catch (PaymentHub.HubDown e) {
            throw ProblemException.unavailable("HUB_UNAVAILABLE",
                    "The payee could not be re-checked at the payment hub; nothing was sent. Repeat the call.");
        }
        boolean same = answer instanceof ProxyFound f && l.payeeNameMasked().equals(f.maskedName());
        if (answer instanceof PaymentHub.ProxyThrottled) {
            throw ProblemException.unavailable("HUB_UNAVAILABLE",
                    "The payee could not be re-checked at the payment hub; nothing was sent. Repeat the call.");
        }
        if (!same) {
            throw ProblemException.conflict("PROXY_LOOKUP_MISMATCH", PROXY_CHANGED_DETAIL);
        }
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
    public View releaseByRepair(String tenantId, String paymentId, String reasonCode, String correlationId) {
        PaymentOrderV2 order = loadForUpdate(tenantId, paymentId);
        return view(commit(apply(order, o -> o.releasedByRepair(reasonCode, clock.instant())), correlationId));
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
            PaymentOrderV2 order = found.get();
            OrderReturnHooks hooks = returnHooks;
            if (hooks != null && update.status() == HubStatus.RETURNED && order.status() != OrderStateV2.SETTLED) {
                // A return only follows settlement. One that overtakes it is kept and applied when the order settles.
                if (order.status().acceptsHubStatus()) {
                    return hooks.hold(order, eventId, update, clock.instant());
                }
                return false;
            }
            Change c = order.applyHub(update, clock.instant());
            commit(c, correlationId, eventId, update);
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

    /**
     * The receipt deadline of the submission: the profile's, and for an overseas order never later than its quote, so a late
     * receipt never executes at a stale rate (hub contract 1.3.0).
     */
    private Instant validUntil(PaymentOrderV2 order, String level, Instant now) {
        Instant byProfile = now.plus(policy.validUntilFor(level));
        if (!"OVERSEAS".equals(order.creditorKind())) {
            return byProfile;
        }
        return overseas().quoteExpiry(order).filter(byProfile::isAfter).orElse(byProfile);
    }

    /** A PROXY creditor, or an overseas one that was named by a confirmed lookup: the destination is the lookup's, not the request's. */
    private static boolean proxied(PaymentOrderV2 o) {
        return "PROXY".equals(o.creditorKind()) || "OVERSEAS".equals(o.creditorKind()) && o.creditorField("proxyLookupId") != null;
    }

    /** Where the hub sends the money: the order's own creditor, or for PROXY the destination its lookup keeps (#292). */
    private record Route(String kind, String accountNumber, String bankCode, String name, String proxyLookupId) {
    }

    /** The order claimed for submission and where it goes, both read in the claim's transaction. */
    private record Claim(PaymentOrderV2 order, Route route, NameCheckRenewal.Reason nameCheckRefusal) {
        Claim(PaymentOrderV2 order, Route route) {
            this(order, route, null);
        }
    }

    /**
     * For a PROXY order, the lookup must be confirmed and unexpired before anything is sent (409 otherwise). A resolve-mode lookup
     * goes as the hub's own lookup reference; a record-mode lookup goes as the account it stored. Nothing comes from the request.
     */
    private Route route(PaymentOrderV2 o) {
        if ("BILLER".equals(o.creditorKind())) {
            // The hub pays an account: the biller's own settlement account kept on the order. An on-us biller has no bank code to send.
            boolean onUs = "ONUS".equals(o.creditorField("settlementMode"));
            return new Route("ACCOUNT", o.creditorField("settlementAccountId"), onUs ? null : o.creditorField("settlementBankCode"),
                    o.creditorField("name"), null);
        }
        if ("OVERSEAS".equals(o.creditorKind()) && !proxied(o)) {
            // A SWIFT beneficiary: the hub is told the IBAN or the account and the bank's code; the extras carry the rest (instruction()).
            // The sealed copy is opened here, for the instruction only. A local clearing code (ABA, IFSC) routes ahead of the BIC.
            OverseasOrders.Beneficiary b = overseas().open(o);
            return new Route("ACCOUNT", b.accountNumber(), b.clearingCode() != null ? b.clearingCode() : b.bic(), b.name(), null);
        }
        if (!proxied(o)) {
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
        boolean xb = "OVERSEAS".equals(o.creditorKind());
        // The hub's amount of an overseas order is what the beneficiary receives; it debits the quote's total for the charge bearer.
        return new Instruction(o.paymentId(), o.endToEndId(), o.uetr(), o.submission().serviceLevel(), xb ? overseas().creditAmount(o) : o.amount(),
                o.requestedExecutionDate(), o.submission().validUntil(), o.debtorAccountId(), debtorName, r.kind(),
                r.accountNumber(), r.bankCode(), r.name(), r.proxyLookupId(), remittanceFor(o), o.holdReference(),
                xb ? overseas().hubExtras(o) : null);
    }

    /**
     * A bill carries the customer's reference to the biller first, then the note the customer typed, within the hub's 140 characters.
     * The hub never gets the number of the bank's own card or loan: it gets the masked form, and the order's own ids tie the payment.
     */
    private String remittanceFor(PaymentOrderV2 o) {
        if (!"BILLER".equals(o.creditorKind())) {
            return o.remittance();
        }
        boolean own = Biller.OWN_CARD.equals(o.creditorField("billerKind")) || Biller.OWN_LOAN.equals(o.creditorField("billerKind"));
        String sealed = o.creditorField("billReferenceEnc");
        String reference = own || sealed == null ? o.creditorField("billReference") : references.open(o.tenantId(), sealed);
        String text = "REF " + reference + (o.remittance() == null ? "" : " " + o.remittance());
        return text.codePointCount(0, text.length()) > 140 ? text.substring(0, text.offsetByCodePoints(0, 140)) : text;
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
        return commit(c, correlationId, null, null);
    }

    private PaymentOrderV2 commit(Change c, String correlationId, String eventId, HubUpdate cause) {
        PaymentOrderV2 committed = commitOne(c, correlationId, false);
        OrderReturnHooks hooks = returnHooks;
        if (hooks == null || committed == null) {
            return committed;
        }
        if (committed.status() == OrderStateV2.RETURNED && c.previous() == OrderStateV2.SETTLED && cause != null) {
            hooks.applied(committed, cause, eventId, clock.instant(), correlationId);
        } else if (committed.status() == OrderStateV2.SETTLED && c.previous() != OrderStateV2.SETTLED) {
            // The order has just settled: a return that overtook the settlement now applies, once.
            var held = hooks.held(committed.tenantId(), committed.paymentId());
            if (held.isPresent()) {
                Change r = committed.applyHub(held.get(), clock.instant());
                if (r.changed()) {
                    PaymentOrderV2 returned = commitOne(r, correlationId, false);
                    hooks.applied(returned, held.get(), eventId, clock.instant(), correlationId);
                    return returned;
                }
            }
        }
        return committed;
    }

    /** {@code waitsForDecision} counts only for a change that holds the order for a check. */
    private PaymentOrderV2 commitOne(Change c, String correlationId, boolean waitsForDecision) {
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
        if (c.order() != null && c.order().status() != c.previous()) {
            PlanAlerts plans = planAlerts.get();
            if (plans != null) {
                plans.orderChanged(c.order(), c.previous(), correlationId);
            }
            var hooks = repairHooks.get();
            if (hooks != null && c.order().status() == OrderStateV2.UNKNOWN) {
                hooks.orderUnknown(c.order().tenantId(), c.order().paymentId(), c.order().reasonCode(), correlationId);
            } else if (hooks != null && c.previous() == OrderStateV2.UNKNOWN) {
                hooks.orderLeftUnknown(c.order().tenantId(), c.order().paymentId(), correlationId);
            }
            var held = holdHooks.get();
            if (held != null && c.order().status() == OrderStateV2.PENDING_REVIEW) {
                held.orderHeld(c.order().tenantId(), c.order().paymentId(), waitsForDecision, correlationId);
            } else if (held != null && c.previous() == OrderStateV2.PENDING_REVIEW) {
                held.orderLeftHold(c.order().tenantId(), c.order().paymentId(), correlationId);
            }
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
