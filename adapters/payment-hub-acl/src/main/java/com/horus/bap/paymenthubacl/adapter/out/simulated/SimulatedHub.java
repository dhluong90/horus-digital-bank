package com.horus.bap.paymenthubacl.adapter.out.simulated;

import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.commons.web.Ulid;
import com.horus.bap.paymenthubacl.application.port.in.HubInbound;
import com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl;
import com.horus.bap.paymenthubacl.application.port.out.PaymentHubBackend;
import com.horus.bap.paymenthubacl.domain.model.CreditAdvice;
import com.horus.bap.paymenthubacl.domain.model.HubCapabilities;
import com.horus.bap.paymenthubacl.domain.model.HubMessage;
import com.horus.bap.paymenthubacl.domain.model.HubStatus;
import com.horus.bap.paymenthubacl.domain.model.Mandate;
import com.horus.bap.paymenthubacl.domain.model.MandateNotice;
import com.horus.bap.paymenthubacl.domain.model.PaymentInstruction;
import com.horus.bap.paymenthubacl.domain.model.RecallAnswer;
import com.horus.bap.paymenthubacl.domain.model.RecallView;
import com.horus.bap.paymenthubacl.domain.model.ServiceLevel;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@code simulated} backend of {@code payment-hub-acl}: a stateful test hub in memory, one per tenant (each tenant is
 * a bank). By default it acknowledges with ACTC and then pushes ACCP, ACSP and ACSC. The control API scripts the hard
 * cases of payment flow design 7.8 per end-to-end id or per time window. A restart is a reset of the test bank.
 *
 * <p>Pushes go to {@link HubInbound} like a webhook: one thread, in order, retried while the ACL cannot take them.
 *
 * <p>With the {@link SimulatedCoreLink} on (#348) the hub and the simulated core share one set of books: a submission is
 * refused with AM04 when the debtor's available balance is short (AC06 when the account blocks debits), a payment that
 * reaches ACSC is debited once with its hub reference, and a return is credited once with its return reference.
 */
public final class SimulatedHub implements PaymentHubBackend, HubSimulatorControl, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(SimulatedHub.class);
    private static final int PUSH_ATTEMPTS = 5;

    /** The scripted cases; SETTLE is what an unscripted order does. */
    enum Scenario {
        SETTLE, REJECT_AT_SUBMIT, REJECT_AFTER_ACCEPT, LATE_STATUS, LOST_STATUS, DUPLICATE_STATUS, OUT_OF_ORDER,
        TIMEOUT_RECEIVED, NOT_RECEIVED, LANDS_LATE, UNAVAILABLE, RETURN_AFTER_SETTLEMENT
    }

    private final SimulatedHubProperties props;
    private final Supplier<HubInbound> inbound;
    private final Clock clock;
    private final SimulatedCoreLink core;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "simulated-hub");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, TenantHub> tenants = new ConcurrentHashMap<>();
    private final AtomicLong messages = new AtomicLong();
    private final SimulatedProxyDirectory directory;
    private final SimulatedMandateBook mandates;

    public SimulatedHub(SimulatedHubProperties props, Supplier<HubInbound> inbound, Clock clock) {
        this(props, inbound, clock, SimulatedCoreLink.OFF);
    }

    public SimulatedHub(SimulatedHubProperties props, Supplier<HubInbound> inbound, Clock clock, SimulatedCoreLink core) {
        this.props = props;
        this.inbound = inbound;
        this.clock = clock;
        this.core = core;
        this.directory = new SimulatedProxyDirectory(props.proxies(), props.ownBankCode(), clock);
        this.mandates = new SimulatedMandateBook(props.mandates(), props.zone(), clock, this::nextMessageId);
    }

    private TenantHub hub(String tenantId) {
        return tenants.computeIfAbsent(tenantId, t -> new TenantHub(props.statusPush(), props.honoursValidUntil(), props.consumesHold()));
    }

    // ---- PaymentHubBackend ---------------------------------------------------------------------------------------

    @Override
    public HubCapabilities capabilities(String tenantId) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            return new HubCapabilities(th.push, true, th.honoursValidUntil, th.consumesHold);
        }
    }

    @Override
    public SubmitOutcome submit(String tenantId, PaymentInstruction in) {
        TenantHub th = hub(tenantId);
        SubmitOutcome refused = checkFunds(tenantId, th, in);
        if (refused != null) {
            return refused;
        }
        Instant now = clock.instant();
        Order order;
        Plan script;
        synchronized (th) {
            Order existing = th.orders.get(in.endToEndId());
            if (existing != null) {
                // Native idempotency on our end-to-end id: the same payment gets the same answer, another is a duplicate.
                return existing.paymentId.equals(in.paymentId())
                        ? new Acknowledged(existing.hubReference, existing.ackStatus, existing.acknowledgedAt)
                        : new Rejected("AM05", null);
            }
            script = Optional.ofNullable(th.scripts.remove(in.endToEndId())).orElse(Plan.settle(in.endToEndId()));
            Scenario scenario = script.scenario();
            if (th.honoursValidUntil && in.expiredAt(now)) {
                return new Rejected(null, null); // never reached: the ACL refuses first
            }
            Window window = th.windowFor(in.serviceLevel(), now);
            if (scenario == Scenario.UNAVAILABLE || (window != null && "CLOSED".equals(window.state))) {
                return new Unavailable();
            }
            if (scenario == Scenario.NOT_RECEIVED) {
                return new TimedOut(); // lost on the way: the hub never holds it
            }
            if (scenario == Scenario.LANDS_LATE) {
                // Stuck in an inbound queue: it reaches the hub after the delay, perhaps after validUntil.
                Plan landing = script;
                later(Optional.ofNullable(script.delay()).orElse(props.lateDelay()), () -> land(tenantId, in, landing));
                return new TimedOut();
            }
            if (scenario == Scenario.REJECT_AT_SUBMIT) {
                return new Rejected(script.isoOr("AM04"), null);
            }
            order = new Order(in, nextReference(th), now, script);
            th.orders.put(in.endToEndId(), order);
            if (window != null) {
                // End of day: the bank's stand-in or store-and-forward holds the order pending (D-081), shown as the
                // acknowledgement, as a pushed event, or only in the status query answer.
                th.held.add(order);
                switch (window.pendingAs) {
                    case "ACK" -> {
                        order.set(HubStatus.PDNG, null, now);
                        order.ackStatus = HubStatus.PDNG;
                        return new Acknowledged(order.hubReference, HubStatus.PDNG, now);
                    }
                    case "EVENT" -> later(props.stepDelay(), () -> advance(tenantId, order, new Step(HubStatus.PDNG, null, Duration.ZERO, true, false)));
                    default -> order.set(HubStatus.PDNG, null, now);
                }
                return new Acknowledged(order.hubReference, HubStatus.ACTC, now);
            }
        }
        schedule(tenantId, order, script);
        if (script.scenario() == Scenario.TIMEOUT_RECEIVED) {
            return new TimedOut(); // the hub holds it, the answer never reaches the ACL
        }
        return new Acknowledged(order.hubReference, HubStatus.ACTC, now);
    }

    /** Scripted outcomes that never reach the hub's funds check: the submission is refused or lost before it. */
    private static final Set<Scenario> BEFORE_FUNDS_CHECK =
            EnumSet.of(Scenario.REJECT_AT_SUBMIT, Scenario.UNAVAILABLE, Scenario.NOT_RECEIVED, Scenario.LANDS_LATE);

    /**
     * The hub's funds check in the linked core (pattern A, D-080), made outside the hub's lock. Null means go on. A
     * submission that carries a {@code holdReference} is covered by the channel hold (pattern B) and is not checked again;
     * a replay, a scripted refusal and a closed window answer as they would without the link.
     */
    private SubmitOutcome checkFunds(String tenantId, TenantHub th, PaymentInstruction in) {
        if (core == SimulatedCoreLink.OFF || in.holdReference() != null) {
            return null;
        }
        synchronized (th) {
            Plan script = th.scripts.get(in.endToEndId());
            Window window = th.windowFor(in.serviceLevel(), clock.instant());
            if (th.orders.containsKey(in.endToEndId()) || (script != null && BEFORE_FUNDS_CHECK.contains(script.scenario()))
                    || (window != null && "CLOSED".equals(window.state))) {
                return null;
            }
        }
        SubmitOutcome refused = switch (core.checkFunds(tenantId, in.debtorAccountId(), in.amount())) {
            case SimulatedCoreLink.Sufficient ok -> null;
            case SimulatedCoreLink.NotChecked n -> null;
            case SimulatedCoreLink.Insufficient i -> new Rejected("AM04", null);
            case SimulatedCoreLink.Blocked b -> new Rejected("AC06", null);
            case SimulatedCoreLink.CoreUnreachable u -> {
                LOG.warn("simulated hub could not check funds for {}: {}", in.endToEndId(), u.why());
                yield new Unavailable();
            }
        };
        if (refused instanceof Rejected) {
            synchronized (th) {
                th.scripts.remove(in.endToEndId()); // refused at submission, like REJECT_AT_SUBMIT: the script is used up
            }
        }
        return refused;
    }

    @Override
    public Optional<HubOrderStatus> status(String tenantId, String endToEndId) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            Order o = th.orders.get(endToEndId);
            return o == null ? Optional.empty()
                    : Optional.of(new HubOrderStatus(o.hubReference, o.status, o.isoReasonCode, o.sequence, o.statusAt));
        }
    }

    @Override
    public RecallOutcome requestRecall(String tenantId, String endToEndId, String recallId, RecallRequest request) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        Order o;
        synchronized (th) {
            o = th.orders.get(endToEndId);
            if (o == null) {
                return new OrderUnknown();
            }
            if (o.status != HubStatus.ACSC) {
                return new RecallNotAllowed();
            }
            if (o.recalls.values().stream().anyMatch(r -> "REQUESTED".equals(r.status()))) {
                return new RecallAlreadyOpen();
            }
            RecallView recall = new RecallView(recallId, endToEndId, "REQUESTED", null, now, null);
            o.recalls.put(recallId, recall);
        }
        boolean accept = !"REJECTED".equals(o.script.recallAnswer());
        String iso = accept ? request.reason() : o.script.isoOr("NARR");
        later(props.recallDelay(), () -> answerRecall(tenantId, o, recallId, accept, iso));
        return new RecallRequested(o.recalls.get(recallId));
    }

    private void answerRecall(String tenantId, Order o, String recallId, boolean accepted, String iso) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        synchronized (th) {
            RecallView r = o.recalls.get(recallId);
            o.recalls.put(recallId, new RecallView(recallId, r.endToEndId(), accepted ? "ACCEPTED" : "REJECTED",
                    accepted ? null : iso, r.requestedAt(), now));
        }
        deliver(() -> inbound.get().receive(tenantId,
                new RecallAnswer(nextMessageId(), o.endToEndId, recallId, accepted, accepted ? null : iso, now)));
        if (accepted) {
            later(props.stepDelay(), () -> returned(tenantId, o, iso, recallId, true));
        }
    }

    @Override
    public Optional<RecallView> recall(String tenantId, String endToEndId, String recallId) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            Order o = th.orders.get(endToEndId);
            return o == null ? Optional.empty() : Optional.ofNullable(o.recalls.get(recallId));
        }
    }

    @Override
    public ProxyOutcome lookupProxy(String tenantId, ProxyQuery query) {
        TenantHub th = hub(tenantId);
        String fault;
        synchronized (th) {
            fault = th.lookupFault;
        }
        switch (fault) {
            case "TIMEOUT" -> throw new HubTimeout("scripted proxy lookup timeout");
            case "UNAVAILABLE" -> throw new HubUnavailable("scripted proxy lookup outage");
            case "RATE_LIMITED" -> {
                return new ProxyRateLimited();
            }
            default -> { }
        }
        return directory.lookup(tenantId, query.proxyType(), query.proxyValue())
                .<ProxyOutcome>map(p -> new ProxyResolved(Ulid.prefixed("plk"), p.maskedName(), p.bankCode(),
                        clock.instant().plus(props.proxyLookupTtl())))
                .orElseGet(ProxyNotFound::new);
    }

    @Override
    public RegistrationOutcome registerProxy(String tenantId, ProxyRegistrationRequest request) {
        return directory.register(tenantId, request);
    }

    @Override
    public List<ProxyRegistration> proxyRegistrations(String tenantId, String customerId) {
        return directory.registrations(tenantId, customerId);
    }

    @Override
    public RemovalOutcome removeProxy(String tenantId, String registrationId, String customerId) {
        return directory.remove(tenantId, registrationId, customerId);
    }

    // ---- GIRO mandates (#313, #314) ----------------------------------------------------------------------------------

    @Override
    public List<Mandate> mandates(String tenantId, String customerId, Mandate.Status status) {
        SimulatedMandateBook.Applied<List<Mandate>> r = mandates.list(tenantId, customerId, status);
        advise(tenantId, r.notices());
        return r.answer();
    }

    @Override
    public Optional<Mandate> mandate(String tenantId, String customerId, String mandateId) {
        SimulatedMandateBook.Applied<Optional<Mandate>> r = mandates.get(tenantId, customerId, mandateId);
        advise(tenantId, r.notices());
        return r.answer();
    }

    @Override
    public MandateOutcome approveMandate(String tenantId, String customerId, String mandateId, com.horus.bap.commons.money.Money limit) {
        return advised(tenantId, mandates.approve(tenantId, customerId, mandateId, limit));
    }

    @Override
    public MandateOutcome setMandateLimit(String tenantId, String customerId, String mandateId, com.horus.bap.commons.money.Money limit,
                                          boolean stepUpProved) {
        return advised(tenantId, mandates.setLimit(tenantId, customerId, mandateId, limit, stepUpProved));
    }

    @Override
    public AccountStateOutcome applyAccountState(String tenantId, String accountId, String accountState, Long stateVersion) {
        SimulatedMandateBook.Applied<AccountStateOutcome> r = mandates.applyAccountState(tenantId, accountId, accountState, stateVersion);
        advise(tenantId, r.notices());
        return r.answer();
    }

    @Override
    public MandateOutcome rejectMandate(String tenantId, String customerId, String mandateId) {
        return advised(tenantId, mandates.reject(tenantId, customerId, mandateId));
    }

    @Override
    public MandateOutcome cancelMandate(String tenantId, String customerId, String mandateId) {
        return advised(tenantId, mandates.cancel(tenantId, customerId, mandateId));
    }

    private MandateOutcome advised(String tenantId, SimulatedMandateBook.Applied<MandateOutcome> r) {
        advise(tenantId, r.notices());
        return r.answer();
    }

    /** Pushes the notices like a webhook, in order. */
    private void advise(String tenantId, List<MandateNotice> notices) {
        for (MandateNotice n : notices) {
            deliver(() -> inbound.get().receive(tenantId, n));
        }
    }

    @Override
    public List<Availability> availability(String tenantId) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        LocalDate businessDate = LocalDate.ofInstant(now, props.zone());
        List<Availability> out = new ArrayList<>();
        synchronized (th) {
            for (ServiceLevel level : ServiceLevel.values()) {
                Window w = th.windowFor(level, now);
                out.add(w == null ? new Availability(level, "OPEN", true, businessDate, null)
                        : new Availability(level, w.state, !"CLOSED".equals(w.state), businessDate, w.endsAt));
            }
        }
        return out;
    }

    // ---- HubSimulatorControl ---------------------------------------------------------------------------------------

    @Override
    public void script(String tenantId, Script script) {
        scenario(script.scenario());
        if (script.sequence() != null) {
            script.sequence().forEach(SimulatedHub::hubStatus);
        }
        TenantHub th = hub(tenantId);
        synchronized (th) {
            th.scripts.put(script.endToEndId(), new Plan(script.endToEndId(), script.scenario(), script.isoReasonCode(),
                    script.delay(), script.sequence(), script.recallAnswer()));
        }
    }

    @Override
    public void openWindow(String tenantId, String state, Set<String> serviceLevels, Duration duration, String pendingAs) {
        if (!Set.of("STAND_IN", "QUEUING", "CLOSED").contains(state)) {
            throw ProblemException.validation("state", "must be STAND_IN, QUEUING or CLOSED");
        }
        String shownAs = pendingAs == null ? "ACK" : pendingAs;
        if (!Set.of("ACK", "EVENT", "QUERY").contains(shownAs)) {
            throw ProblemException.validation("pendingAs", "must be ACK, EVENT or QUERY");
        }
        if (duration == null || duration.isNegative() || duration.isZero()) {
            throw ProblemException.validation("durationSeconds", "must be greater than zero");
        }
        EnumSet<ServiceLevel> levels = EnumSet.noneOf(ServiceLevel.class);
        if (serviceLevels == null || serviceLevels.isEmpty()) {
            levels = EnumSet.allOf(ServiceLevel.class);
        } else {
            for (String s : serviceLevels) {
                try {
                    levels.add(ServiceLevel.valueOf(s));
                } catch (IllegalArgumentException e) {
                    throw ProblemException.validation("serviceLevels", "unknown service level " + s);
                }
            }
        }
        TenantHub th = hub(tenantId);
        synchronized (th) {
            if (th.window != null && th.window.closer != null) {
                th.window.closer.cancel(false);
            }
            Window w = new Window(state, levels, clock.instant().plus(duration), shownAs);
            w.closer = scheduler.schedule(() -> closeWindow(tenantId), duration.toMillis(), TimeUnit.MILLISECONDS);
            th.window = w;
        }
    }

    @Override
    public int closeWindow(String tenantId) {
        TenantHub th = hub(tenantId);
        List<Order> released;
        synchronized (th) {
            if (th.window != null && th.window.closer != null) {
                th.window.closer.cancel(false);
            }
            th.window = null;
            released = List.copyOf(th.held);
            th.held.clear();
        }
        released.forEach(o -> schedule(tenantId, o, o.script)); // PDNG is followed by ACCP, ACSP, ACSC (review of #267)
        return released.size();
    }

    @Override
    public void mode(String tenantId, Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            if (statusPush != null) {
                th.push = statusPush;
            }
            if (honoursValidUntil != null) {
                th.honoursValidUntil = honoursValidUntil;
            }
            if (consumesHold != null) {
                th.consumesHold = consumesHold;
            }
        }
    }

    @Override
    public void lookupFault(String tenantId, String fault) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            th.lookupFault = fault;
        }
    }

    @Override
    public String describe(String tenantId) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            return "statusPush=" + th.push + " honoursValidUntil=" + th.honoursValidUntil + " consumesHold=" + th.consumesHold
                    + " window=" + (th.window == null ? "none" : th.window.state + " until " + th.window.endsAt)
                    + " lookupFault=" + th.lookupFault + " held=" + th.held.size() + " orders=" + th.orders.size();
        }
    }

    @Override
    public String creditAccount(String tenantId, Credit credit) {
        Instant now = clock.instant();
        String messageId = credit.hubMessageId() != null ? credit.hubMessageId() : nextMessageId();
        // The hub's reference follows the message id, so a repeated message is one booking and one event.
        String reference = "CR-" + messageId;
        String uetr = UUID.nameUUIDFromBytes((tenantId + ":" + messageId).getBytes(StandardCharsets.UTF_8)).toString();
        CreditAdvice advice = new CreditAdvice(messageId, credit.accountId(), credit.amount(), null, uetr, reference,
                credit.counterpartyNameMasked(), credit.serviceLevel(), now);
        // The bank books first and then advises: the core is credited once, keyed by the hub reference.
        deliver(() -> core.credit(tenantId, credit.accountId(), credit.amount(), reference));
        deliver(() -> inbound.get().receive(tenantId, advice));
        return messageId;
    }

    @Override
    public boolean setProxy(String tenantId, String proxyType, String proxyValue, String maskedName, String bankCode) {
        return directory.set(tenantId, proxyType, proxyValue, maskedName, bankCode);
    }

    @Override
    public String raiseMandateRequest(String tenantId, MandateRequest request) {
        SimulatedMandateBook.Applied<Mandate> r = mandates.raise(tenantId, request);
        advise(tenantId, r.notices());
        Mandate m = r.answer();
        // The organisation's own expiry: an unanswered request lapses by itself, advised once.
        later(Duration.between(clock.instant(), m.requestExpiresAt()).plusMillis(1), () -> advise(tenantId,
                mandates.lapse(tenantId, m.mandateId()).notices()));
        return m.mandateId();
    }

    @Override
    public void cancelMandateAsBiller(String tenantId, String mandateId) {
        SimulatedMandateBook.Applied<Optional<Mandate>> r = mandates.billerCancel(tenantId, mandateId);
        advise(tenantId, r.notices());
        Mandate m = r.answer().orElseThrow(() -> ProblemException.notFound("MANDATE_NOT_FOUND", "No mandate " + mandateId + "."));
        if (m.status() != Mandate.Status.CANCELLED || !"BILLER".equals(m.endedBy())) {
            throw ProblemException.conflict("MANDATE_STATE_CONFLICT", "The mandate is " + m.status() + ", not ACTIVE.");
        }
    }

    @Override
    public DebitResult raiseDebit(String tenantId, String mandateId, com.horus.bap.commons.money.Money amount, String debitId) {
        String id = debitId == null || debitId.isBlank() ? "DBT-" + nextMessageId() : debitId;
        SimulatedMandateBook.Applied<SimulatedMandateBook.Pre> pre = mandates.decideDebit(tenantId, mandateId, amount, id);
        advise(tenantId, pre.notices());
        return switch (pre.answer()) {
            case SimulatedMandateBook.Unknown u -> throw ProblemException.notFound("MANDATE_NOT_FOUND", "No mandate " + mandateId + ".");
            case SimulatedMandateBook.BadCurrency c -> throw ProblemException.validation("amount", "must be in the currency of the mandate");
            case SimulatedMandateBook.Decided d -> d.result();
            case SimulatedMandateBook.Pending p -> {
                // Within the mandate: the bank's core is the last check. The core is booked once, keyed by the debit id.
                String reason = null;
                String iso = null;
                switch (core.checkFunds(tenantId, p.mandate().accountId(), amount)) {
                    case SimulatedCoreLink.Insufficient i -> {
                        reason = "INSUFFICIENT_FUNDS";
                        iso = "AM04";
                    }
                    // The control contract has no account-blocked reason for a debit, so a blocked account is refused as short of funds.
                    case SimulatedCoreLink.Blocked b -> {
                        reason = "INSUFFICIENT_FUNDS";
                        iso = "AM04";
                    }
                    case SimulatedCoreLink.CoreUnreachable u -> throw ProblemException.unavailable("HUB_UNAVAILABLE",
                            "The simulated core could not be asked, so the debit was not decided.");
                    case SimulatedCoreLink.Sufficient s -> { }
                    case SimulatedCoreLink.NotChecked n -> { }
                }
                SimulatedMandateBook.Applied<DebitResult> done = mandates.advise(tenantId, p.mandate(), amount, id, reason, iso);
                if (reason == null && !done.notices().isEmpty()) {
                    deliver(() -> core.debit(tenantId, p.mandate().accountId(), amount, "DD-" + id, null));
                }
                advise(tenantId, done.notices());
                yield done.answer();
            }
        };
    }

    @Override
    public void reset(String tenantId) {
        mandates.reset(tenantId);
        directory.reset(tenantId);
        TenantHub old = tenants.remove(tenantId);
        if (old != null && old.window != null && old.window.closer != null) {
            old.window.closer.cancel(false);
        }
    }

    @Override
    public void close() {
        scheduler.shutdownNow();
    }

    // ---- the hub's own progression -----------------------------------------------------------------------------------

    /** Plans the statuses that follow the acknowledgement, as the script says. */
    private void schedule(String tenantId, Order o, Plan script) {
        Duration step = props.stepDelay();
        Scenario scenario = script.scenario();
        // A hub that received a timed-out submission may be slow to move it on; the script can say how slow.
        Duration offset = scenario == Scenario.TIMEOUT_RECEIVED && script.delay() != null ? script.delay() : Duration.ZERO;
        List<Step> steps = new ArrayList<>();
        if (script.sequence() != null && !script.sequence().isEmpty() && scenario != Scenario.OUT_OF_ORDER) {
            for (int i = 0; i < script.sequence().size(); i++) {
                HubStatus st = hubStatus(script.sequence().get(i));
                steps.add(new Step(st, st == HubStatus.RJCT ? script.isoOr("AC04") : null, step.multipliedBy(i + 1L),
                        scenario != Scenario.LOST_STATUS || i < script.sequence().size() - 1, scenario == Scenario.DUPLICATE_STATUS));
            }
            steps.forEach(s -> later(s.after.plus(offset), () -> advance(tenantId, o, s)));
            return;
        }
        switch (scenario) {
            case REJECT_AFTER_ACCEPT -> {
                steps.add(new Step(HubStatus.ACCP, null, step, true, false));
                steps.add(new Step(HubStatus.RJCT, script.isoOr("AC04"), step.multipliedBy(2), true, false));
            }
            case OUT_OF_ORDER -> {
                List<String> order = script.sequence() == null || script.sequence().isEmpty()
                        ? List.of("ACCP", "ACSC", "ACSP") : script.sequence();
                for (int i = 0; i < order.size(); i++) {
                    steps.add(new Step(hubStatus(order.get(i)), null, step.multipliedBy(i + 1L), true, false));
                }
            }
            default -> {
                boolean dup = scenario == Scenario.DUPLICATE_STATUS;
                steps.add(new Step(HubStatus.ACCP, null, step, true, dup));
                steps.add(new Step(HubStatus.ACSP, null, step.multipliedBy(2), true, dup));
                Duration settleAt = scenario == Scenario.LATE_STATUS
                        ? Optional.ofNullable(script.delay()).orElse(props.lateDelay()) : step.multipliedBy(3);
                steps.add(new Step(HubStatus.ACSC, null, settleAt, scenario != Scenario.LOST_STATUS, dup));
                if (scenario == Scenario.RETURN_AFTER_SETTLEMENT) {
                    Duration after = Optional.ofNullable(script.delay()).orElse(step);
                    later(settleAt.plus(after), () -> returned(tenantId, o, script.isoOr("AC04"), null, false));
                }
            }
        }
        for (Step s : steps) {
            later(s.after.plus(offset), () -> advance(tenantId, o, s));
        }
    }

    /** A LANDS_LATE submission reaches the hub. A hub that honours validUntil drops it once validUntil has passed. */
    private void land(String tenantId, PaymentInstruction in, Plan script) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        Order order;
        synchronized (th) {
            if (th.orders.containsKey(in.endToEndId())) {
                return;
            }
            if (th.honoursValidUntil && in.expiredAt(now)) {
                LOG.info("simulated hub dropped {}: it landed after validUntil", in.endToEndId());
                return;
            }
            order = new Order(in, nextReference(th), now, script);
            th.orders.put(in.endToEndId(), order);
        }
        schedule(tenantId, order, Plan.settle(in.endToEndId()));
    }

    private void advance(String tenantId, Order o, Step s) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        HubMessage message;
        boolean push;
        boolean settles;
        boolean consumeHold;
        synchronized (th) {
            if (th.orders.get(o.endToEndId) != o) {
                return; // reset meanwhile
            }
            settles = !o.status.isFinal() && s.status == HubStatus.ACSC; // only the first move to ACSC debits
            consumeHold = th.consumesHold && o.holdReference != null;
            // The status of record never leaves a final status; a stale push still goes out, as a real hub may send it.
            if (!o.status.isFinal()) {
                o.set(s.status, s.iso, now);
            } else {
                o.sequence++;
            }
            message = HubMessage.status(nextMessageId(), o.endToEndId, o.hubReference, s.status, s.iso, o.sequence, now);
            push = s.push && th.push;
        }
        if (settles) {
            // Settled: the core is debited once, keyed by the hub reference, before the status goes out.
            String holdId = consumeHold ? o.holdReference : null;
            deliver(() -> core.debit(tenantId, o.debtorAccountId, o.amount, o.hubReference, holdId));
        }
        if (push) {
            deliver(() -> inbound.get().receive(tenantId, message));
            if (s.duplicate) {
                deliver(() -> inbound.get().receive(tenantId, message)); // same hub message id, sent twice
            }
        }
    }

    /** A pacs.004 return, or the return that follows an accepted recall. */
    private void returned(String tenantId, Order o, String iso, String recallId, boolean fromRecall) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        HubMessage message;
        boolean push;
        synchronized (th) {
            if (th.orders.get(o.endToEndId) != o || o.status != HubStatus.ACSC) {
                return; // a return comes only after settlement
            }
            o.set(HubStatus.RETURNED, iso, now);
            message = new HubMessage(nextMessageId(), o.endToEndId, o.hubReference, HubStatus.RETURNED, iso, o.sequence, now,
                    o.amount, "RTN-" + o.hubReference, fromRecall ? recallId : null);
            push = th.push;
        }
        // The money comes back: the core is credited once, keyed by the return reference.
        deliver(() -> core.credit(tenantId, o.debtorAccountId, o.amount, message.returnReference()));
        if (push) {
            deliver(() -> inbound.get().receive(tenantId, message));
        }
    }

    private void later(Duration after, Runnable task) {
        scheduler.schedule(() -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                LOG.warn("simulated hub task failed: {}", e.toString());
            }
        }, after.toMillis(), TimeUnit.MILLISECONDS);
    }

    /** Delivers like a webhook: retried while the ACL cannot take it, then given up (the ACL's poll or query recovers). */
    private void deliver(Runnable push) {
        deliver(push, 1);
    }

    private void deliver(Runnable push, int attempt) {
        try {
            push.run();
        } catch (RuntimeException e) {
            if (attempt < PUSH_ATTEMPTS) {
                scheduler.schedule(() -> deliver(push, attempt + 1), props.stepDelay().toMillis(), TimeUnit.MILLISECONDS);
            } else {
                LOG.warn("simulated hub gave up a push after {} attempts: {}", attempt, e.toString());
            }
        }
    }

    private String nextMessageId() {
        return "msg-" + String.format(Locale.ROOT, "%06d", messages.incrementAndGet());
    }

    private String nextReference(TenantHub th) {
        return "HUB-" + DateTimeFormatter.BASIC_ISO_DATE.format(LocalDate.ofInstant(clock.instant(), props.zone()))
                + "-" + String.format(Locale.ROOT, "%06d", ++th.referenceSequence);
    }

    static Scenario scenario(String name) {
        try {
            return Scenario.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw ProblemException.validation("scenario", "must be one of " + Arrays.toString(Scenario.values()));
        }
    }

    static HubStatus hubStatus(String name) {
        try {
            HubStatus s = HubStatus.valueOf(name);
            if (s == HubStatus.NOT_FOUND || s == HubStatus.RETURNED) {
                throw new IllegalArgumentException();
            }
            return s;
        } catch (IllegalArgumentException | NullPointerException e) {
            throw ProblemException.validation("sequence", "statuses are ACTC, ACCP, PDNG, ACSP, ACSC or RJCT");
        }
    }

    // ---- state ---------------------------------------------------------------------------------------------------------

    private static final class TenantHub {
        final Map<String, Order> orders = new HashMap<>();
        final Map<String, Plan> scripts = new HashMap<>();
        final List<Order> held = new ArrayList<>();
        Window window;
        boolean push;
        boolean honoursValidUntil;
        boolean consumesHold;
        long referenceSequence;
        /** NONE, TIMEOUT, UNAVAILABLE or RATE_LIMITED: how every proxy lookup fails (simulator control). */
        String lookupFault = "NONE";

        TenantHub(boolean push, boolean honoursValidUntil, boolean consumesHold) {
            this.push = push;
            this.honoursValidUntil = honoursValidUntil;
            this.consumesHold = consumesHold;
        }

        Window windowFor(ServiceLevel level, Instant now) {
            return window != null && window.levels.contains(level) && now.isBefore(window.endsAt) ? window : null;
        }
    }

    private static final class Window {
        final String state;
        final Set<ServiceLevel> levels;
        final Instant endsAt;
        final String pendingAs;
        ScheduledFuture<?> closer;

        Window(String state, Set<ServiceLevel> levels, Instant endsAt, String pendingAs) {
            this.state = state;
            this.levels = levels;
            this.endsAt = endsAt;
            this.pendingAs = pendingAs;
        }
    }

    private static final class Order {
        final String paymentId;
        final String endToEndId;
        final String hubReference;
        final com.horus.bap.commons.money.Money amount;
        final Instant acknowledgedAt;
        final String holdReference;
        final String debtorAccountId;
        final Plan script;
        final Map<String, RecallView> recalls = new HashMap<>();
        HubStatus ackStatus = HubStatus.ACTC;
        HubStatus status = HubStatus.ACTC;
        String isoReasonCode;
        long sequence = 1;
        Instant statusAt;

        Order(PaymentInstruction in, String hubReference, Instant now, Plan script) {
            this.paymentId = in.paymentId();
            this.endToEndId = in.endToEndId();
            this.hubReference = hubReference;
            this.amount = in.amount();
            this.acknowledgedAt = now;
            this.holdReference = in.holdReference();
            this.debtorAccountId = in.debtorAccountId();
            this.statusAt = now;
            this.script = script;
        }

        void set(HubStatus next, String iso, Instant at) {
            status = next;
            isoReasonCode = iso;
            statusAt = at;
            sequence++;
        }
    }

    private record Step(HubStatus status, String iso, Duration after, boolean push, boolean duplicate) {
    }

    /** A control script with its scenario parsed. */
    private record Plan(String endToEndId, Scenario scenario, String isoReasonCode, Duration delay, List<String> sequence,
                          String recallAnswer) {

        Plan(String endToEndId, String scenario, String isoReasonCode, Duration delay, List<String> sequence, String recallAnswer) {
            this(endToEndId, SimulatedHub.scenario(scenario), isoReasonCode, delay, sequence, recallAnswer);
        }

        static Plan settle(String endToEndId) {
            return new Plan(endToEndId, Scenario.SETTLE, null, null, null, null);
        }

        String isoOr(String fallback) {
            return isoReasonCode == null || isoReasonCode.isBlank() ? fallback : isoReasonCode;
        }
    }
}
