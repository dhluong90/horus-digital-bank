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
import com.horus.bap.commons.money.Money;
import com.horus.bap.paymenthubacl.domain.model.TrackingStep;
import com.horus.bap.paymenthubacl.domain.model.TrackingUpdate;
import java.math.BigDecimal;
import java.math.RoundingMode;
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
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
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
 *
 * <p>A transfer to an account at this bank (creditor kind ACCOUNT with no bank code or this bank's own code, #591) is a book
 * transfer: the hub refuses it with AC01 when the core does not know the creditor account, and at ACSC books both legs under the
 * one hub reference, the debit on the debtor and the credit on the creditor, so the bank's books stay balanced. Its return
 * reverses both legs under the return reference.
 *
 * <p>A PayNow payment whose proxy lookup resolved to a registration at this bank (#602) is the same book transfer: the hub keeps
 * the account behind each lookup id it hands out and credits that account. At submission a book transfer is refused with AC01 when
 * the creditor account is the debtor's own or no account stands behind the proxy, and with AG01 when the creditor account is held
 * in another currency than the payment. A book transfer is settled (ACSC) only once both legs are booked; when a leg still cannot
 * be booked after every attempt the order stays at its last status, never final, so the bank's status checks mark the payment
 * UNKNOWN and send it to the repair queue, and {@link #describe} counts it as unbooked.
 */
public final class SimulatedHub implements PaymentHubBackend, HubSimulatorControl, AutoCloseable {

    private static final Logger LOG = LoggerFactory.getLogger(SimulatedHub.class);
    private static final int PUSH_ATTEMPTS = 5;
    private static final int MAX_QUOTES = 10_000;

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
        Money debit = debitAmount(tenantId, th, in, clock.instant());
        SubmitOutcome refused = debit == null ? null : checkFunds(tenantId, th, in, debit);
        if (refused == null) {
            refused = checkCreditor(tenantId, th, in);
        }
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
            // A firm quote the hub does not know, has let lapse or was taken for another payment is refused before anything else
            // happens to the order, and leaves its script for the next try (#352).
            FxQuoteRefused badQuote = quoteProblem(tenantId, th, in, now);
            if (badQuote != null) {
                return badQuote;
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
            order = new Order(in, nextReference(th), now, script, businessDate(now), debit == null ? in.amount() : debit,
                    onUsAccount(th, in));
            consume(th, in); // single use: the quote belongs to this order from here on, in the same lock as the check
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
    private SubmitOutcome checkFunds(String tenantId, TenantHub th, PaymentInstruction in, Money debit) {
        if (core == SimulatedCoreLink.OFF || in.holdReference() != null || answeredWithoutTheCore(th, in)) {
            return null;
        }
        SubmitOutcome refused = switch (core.checkFunds(tenantId, in.debtorAccountId(), debit)) {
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

    /** A replay, a scripted refusal or loss before the checks, and a closed window answer as they would without the core link. */
    private boolean answeredWithoutTheCore(TenantHub th, PaymentInstruction in) {
        synchronized (th) {
            Plan script = th.scripts.get(in.endToEndId());
            Window window = th.windowFor(in.serviceLevel(), clock.instant());
            return th.orders.containsKey(in.endToEndId()) || (script != null && BEFORE_FUNDS_CHECK.contains(script.scenario()))
                    || (window != null && "CLOSED".equals(window.state));
        }
    }

    /**
     * A book transfer needs a creditor account the core knows, in the payment's currency, other than the debtor's own (#591, #602):
     * anything else is refused before anything is booked, so a settled transfer can always credit what it debited. Made outside the
     * hub's lock; null means go on.
     */
    private SubmitOutcome checkCreditor(String tenantId, TenantHub th, PaymentInstruction in) {
        OnUs onUs = onUsCreditor(th, in);
        if (onUs == null || answeredWithoutTheCore(th, in)) {
            return null;
        }
        if (onUs.accountId() != null && onUs.accountId().equals(in.debtorAccountId())) {
            return refuseAtSubmit(th, in, "AC01"); // the debtor paying its own account
        }
        if (core == SimulatedCoreLink.OFF) {
            return null; // without the core link nothing is booked, so an on-us proxy needs no account behind it
        }
        if (onUs.accountId() == null) {
            return refuseAtSubmit(th, in, "AC01"); // nothing stands behind the proxy to credit
        }
        return switch (core.checkAccount(tenantId, onUs.accountId(), in.amount().currency().getCurrencyCode())) {
            case KNOWN -> null;
            case UNKNOWN -> refuseAtSubmit(th, in, "AC01");
            case OTHER_CURRENCY -> refuseAtSubmit(th, in, "AG01");
            case UNREACHABLE -> {
                LOG.warn("simulated hub could not check the creditor account of {}", in.endToEndId());
                yield new Unavailable();
            }
        };
    }

    private SubmitOutcome refuseAtSubmit(TenantHub th, PaymentInstruction in, String iso) {
        synchronized (th) {
            th.scripts.remove(in.endToEndId()); // refused at submission: the script is used up
        }
        return new Rejected(iso, null);
    }

    /** The creditor of a book transfer inside this bank; {@code accountId} is null when nothing stands behind an on-us proxy. */
    private record OnUs(String accountId) {
    }

    /**
     * The creditor when the order is a transfer to an account at this bank, else null: an ACCOUNT creditor with no bank code or this
     * bank's own, or a PROXY creditor whose lookup this hub resolved to a registration at this bank (#602).
     */
    private OnUs onUsCreditor(TenantHub th, PaymentInstruction in) {
        PaymentInstruction.Creditor c = in.creditor();
        if (c == null || in.overseas()) {
            return null;
        }
        if ("PROXY".equals(c.kind())) {
            ResolvedProxy p;
            synchronized (th) {
                p = c.proxyLookupId() == null ? null : th.lookups.get(c.proxyLookupId());
            }
            return p != null && ownBank(p.bankCode()) ? new OnUs(p.accountId()) : null;
        }
        if (!"ACCOUNT".equals(c.kind()) || c.accountId() == null || c.accountId().isBlank()) {
            return null;
        }
        return c.bankCode() == null || c.bankCode().isBlank() || ownBank(c.bankCode()) ? new OnUs(c.accountId()) : null;
    }

    private boolean ownBank(String bankCode) {
        return bankCode != null && bankCode.equalsIgnoreCase(props.ownBankCode());
    }

    private String onUsAccount(TenantHub th, PaymentInstruction in) {
        OnUs onUs = onUsCreditor(th, in);
        return onUs == null ? null : onUs.accountId();
    }

    @Override
    public Optional<HubOrderStatus> status(String tenantId, String endToEndId) {
        TenantHub th = hub(tenantId);
        synchronized (th) {
            Order o = th.orders.get(endToEndId);
            return o == null ? Optional.empty()
                    : Optional.of(new HubOrderStatus(o.hubReference, o.status, o.isoReasonCode, o.sequence, o.statusAt, o.lastTracking));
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
                .<ProxyOutcome>map(p -> resolved(th, p))
                .orElseGet(ProxyNotFound::new);
    }

    /**
     * Hands out a lookup id and keeps what it resolved to, so a payment to it reaches the account the payer confirmed even if the
     * proxy moves later (#602). Lookups long past their validity are dropped.
     */
    private ProxyResolved resolved(TenantHub th, SimulatedProxyDirectory.Entry p) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(props.proxyLookupTtl());
        String lookupId = Ulid.prefixed("plk");
        synchronized (th) {
            th.lookups.values().removeIf(l -> l.expiresAt().plus(props.proxyLookupTtl()).isBefore(now));
            th.lookups.put(lookupId, new ResolvedProxy(p.bankCode(), p.accountId(), expiresAt));
        }
        return new ProxyResolved(lookupId, p.maskedName(), p.bankCode(), expiresAt, p.registeredName());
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
                    + " lookupFault=" + th.lookupFault + " held=" + th.held.size() + " orders=" + th.orders.size()
                    + " quotes=" + th.quotes.size() + " trackingDue=" + th.tracking.size()
                    + " unbooked=" + th.orders.values().stream().filter(o -> o.unbooked).count() + " clock=" + clock.instant();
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
        deliver(() -> core.credit(tenantId, credit.accountId(), credit.amount(), reference,
                new SimulatedCoreLink.EntryDetail("CREDIT", credit.counterpartyNameMasked(), null)));
        deliver(() -> inbound.get().receive(tenantId, advice));
        return messageId;
    }

    @Override
    public boolean setProxy(String tenantId, String proxyType, String proxyValue, String maskedName, String bankCode,
                            String registeredName) {
        return directory.set(tenantId, proxyType, proxyValue, maskedName, bankCode, registeredName);
    }

    // ---- firm FX quotes (#352) ----------------------------------------------------------------------------------------

    @Override
    public FxQuoteOutcome requestFxQuote(String tenantId, FxQuoteQuery q) {
        SimulatedHubProperties.Fx fx = props.fx().forTenant(tenantId);
        String from = q.amount().currency().getCurrencyCode();
        String level = q.serviceLevel().name();
        if (!fx.feeCurrency().equals(q.debitCurrency())) {
            return new FxPairNotSupported();
        }
        Optional<SimulatedHubProperties.Rate> rate = fx.rates().stream()
                .filter(r -> r.from().equals(from) && r.to().equals(q.debitCurrency())).findFirst();
        Instant now = clock.instant();
        // Per service level and option, the row with the latest effective date on or before today holds (D-134).
        LocalDate today = businessDate(now);
        Map<String, SimulatedHubProperties.Fee> latest = new java.util.TreeMap<>();
        for (SimulatedHubProperties.Fee f : fx.fees()) {
            if (f.serviceLevel().equals(level) && (f.effectiveFrom() == null || !f.effectiveFrom().isAfter(today))) {
                latest.merge(f.chargeBearer(), f, (x, y) -> eff(y).isAfter(eff(x)) || eff(y).equals(eff(x)) ? y : x);
            }
        }
        if (rate.isEmpty() || latest.isEmpty()) {
            return new FxPairNotSupported();
        }
        BigDecimal rateValue = new BigDecimal(rate.get().rate());
        java.util.Currency debitCurrency = java.util.Currency.getInstance(q.debitCurrency());
        BigDecimal convertedAmount = q.amount().amount().multiply(rateValue).setScale(debitCurrency.getDefaultFractionDigits(), fx.rounding());
        Money converted = new Money(debitCurrency, convertedAmount);
        if (overCap(fx, from, level, q.debitCurrency(), converted.minorUnits())) {
            return new FxCorridorCapExceeded();
        }
        List<FxFeeOption> options = new ArrayList<>();
        for (String bearer : List.of("OUR", "SHA", "BEN")) {
            SimulatedHubProperties.Fee f = latest.get(bearer);
            if (f != null) {
                Money fee = Money.ofMinor(q.debitCurrency(), f.minor());
                options.add(new FxFeeOption(bearer, fee, converted.plus(fee), "BEN".equals(bearer))); // BEN: intermediary fees are an estimate (D-135)
            }
        }
        Quote quote = new Quote(Ulid.prefixed("fxq"), q.serviceLevel(), q.amount(), q.debitCurrency(), q.customerId(), q.debtorAccountId(),
                rateValue, now.plus(fx.ttl(level)), options);
        TenantHub th = hub(tenantId);
        synchronized (th) {
            th.quotes.values().removeIf(old -> now.isAfter(old.expiresAt.plus(Duration.ofHours(1)))); // a lapsed quote is kept an hour, to say "expired"
            if (th.quotes.size() >= MAX_QUOTES) {
                throw new HubUnavailable("too many open quotes");
            }
            th.quotes.put(quote.id, quote);
        }
        return new FxQuoted(new FxQuote(quote.id, q.serviceLevel(), q.amount(), from, q.debitCurrency(),
                rateValue.setScale(8, RoundingMode.HALF_UP).toPlainString(), converted, displayRate(rate.get(), rateValue), options, now,
                quote.expiresAt));
    }

    private static LocalDate eff(SimulatedHubProperties.Fee f) {
        return f.effectiveFrom() == null ? LocalDate.MIN : f.effectiveFrom();
    }

    /** The rate in the direction the bank shows it (D-138), 4 decimals half up; display only. */
    private static FxDisplayRate displayRate(SimulatedHubProperties.Rate r, BigDecimal rate) {
        if (r.displayBase() != null && r.displayBase().equals(r.to())) {
            return new FxDisplayRate(r.to(), r.from(), BigDecimal.ONE.divide(rate, 4, RoundingMode.HALF_UP).toPlainString());
        }
        return new FxDisplayRate(r.from(), r.to(), rate.setScale(4, RoundingMode.HALF_UP).toPlainString());
    }

    /**
     * The cap that holds for a payment to this corridor, the currency the beneficiary receives (D-132): a cap of the corridor beats
     * one for every corridor, and one for the route beats one for every route. True when the converted amount is over it.
     */
    private static boolean overCap(SimulatedHubProperties.Fx fx, String corridor, String level, String debitCurrency, long convertedMinor) {
        return fx.caps().stream()
                .filter(c -> c.currency().equals(debitCurrency) && (c.corridor().equals(corridor) || c.corridor().equals("*"))
                        && (c.serviceLevel() == null || c.serviceLevel().equals(level)))
                .max(Comparator.comparingInt((SimulatedHubProperties.Cap c) -> (c.corridor().equals("*") ? 0 : 2)
                        + (c.serviceLevel() == null ? 0 : 1)))
                .map(c -> convertedMinor > c.maxMinor()).orElse(false);
    }

    /**
     * Why the hub refuses the quote an order names, or null when it is good: an overseas order must name one; it must be known to
     * this tenant, not used by another order, not lapsed, bound to this customer, debit account, amount and service level, and
     * the corridor's cap is checked again on the amount submitted. Called with the hub's lock held, or for a read-only peek.
     */
    private String quoteRefusal(String tenantId, TenantHub th, PaymentInstruction in, Instant now) {
        if (in.fxQuoteId() == null) {
            return in.overseas() ? "FX_QUOTE_REQUIRED" : null;
        }
        Quote q = th.quotes.get(in.fxQuoteId());
        if (q == null) {
            return "FX_QUOTE_UNKNOWN";
        }
        if (q.consumedBy != null) {
            return "FX_QUOTE_USED";
        }
        if (!now.isBefore(q.expiresAt)) {
            return "FX_QUOTE_EXPIRED";
        }
        if (!q.matches(in)) {
            return "FX_QUOTE_MISMATCH";
        }
        BigDecimal converted = in.amount().amount().multiply(q.rate)
                .setScale(java.util.Currency.getInstance(q.debitCurrency).getDefaultFractionDigits(), props.fx().forTenant(tenantId).rounding());
        long convertedMinor = new Money(java.util.Currency.getInstance(q.debitCurrency), converted).minorUnits();
        return overCap(props.fx().forTenant(tenantId), in.amount().currency().getCurrencyCode(), in.serviceLevel().name(), q.debitCurrency,
                convertedMinor) ? "CORRIDOR_CAP_EXCEEDED" : null;
    }

    /** Marks the quote an accepted order names as used by it; called with the hub's lock held, at the moment the order is created. */
    private static void consume(TenantHub th, PaymentInstruction in) {
        if (in.fxQuoteId() != null) {
            Quote q = th.quotes.get(in.fxQuoteId());
            if (q != null) {
                q.consumedBy = in.endToEndId();
            }
        }
    }

    /** The debit for an order: the quote's total for its fee option when it names a good quote, else its own amount; null when the quote is refused. */
    private Money debitAmount(String tenantId, TenantHub th, PaymentInstruction in, Instant now) {
        if (in.fxQuoteId() == null && !in.overseas()) {
            return in.amount();
        }
        synchronized (th) {
            if (th.orders.containsKey(in.endToEndId())) {
                return in.amount(); // a replay: the order exists and keeps its own debit
            }
            if (quoteRefusal(tenantId, th, in, now) != null) {
                return null; // quoteProblem() names it
            }
            return th.quotes.get(in.fxQuoteId()).total(in.chargeBearer());
        }
    }

    private FxQuoteRefused quoteProblem(String tenantId, TenantHub th, PaymentInstruction in, Instant now) {
        String code = quoteRefusal(tenantId, th, in, now);
        return code == null ? null : new FxQuoteRefused(code);
    }

    // ---- the daily order report (#351) ----------------------------------------------------------------------------------

    @Override
    public Optional<OrderReportData> orderReport(String tenantId, LocalDate businessDate, ServiceLevel level) {
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        LocalDate today = businessDate(now);
        List<ReportedOrder> out = new ArrayList<>();
        synchronized (th) {
            for (Order o : th.orders.values()) {
                if (o.businessDate.equals(businessDate) && (level == null || o.serviceLevel == level)) {
                    out.add(new ReportedOrder(o.endToEndId, o.uetr, o.hubReference, o.status, o.isoReasonCode, o.amount, o.serviceLevel,
                            cycleOf(o), o.statusAt));
                }
            }
        }
        java.time.ZonedDateTime start = businessDate.atStartOfDay(props.zone());
        return Optional.of(new OrderReportData(out, today, businessDate.isBefore(today), now, start.toInstant(),
                businessDate.plusDays(1).atStartOfDay(props.zone()).toInstant()));
    }

    /** The cycle an order settles in: set once it is in settlement (ACSP and after), four six-hour cycles a day. */
    private String cycleOf(Order o) {
        if (o.settlementCycle != null) {
            return o.settlementCycle;
        }
        if (o.status != HubStatus.ACSP && o.status != HubStatus.ACSC && o.status != HubStatus.RETURNED) {
            return null;
        }
        java.time.ZonedDateTime at = o.statusAt.atZone(props.zone());
        String scheme = switch (o.serviceLevel) {
            case INSTANT -> "FAST";
            case GIRO -> "GIRO";
            case HIGH_VALUE -> "MEPS";
            case XB_PAYNOW -> "XBPN";
            case SWIFT -> "SWIFT";
        };
        return scheme + "-" + at.toLocalDate() + "-" + (at.getHour() / 6 + 1);
    }

    @Override
    public String injectOrder(String tenantId, InjectedOrder in) {
        HubStatus status = in.hubStatus() == null ? HubStatus.ACSC : hubStatus(in.hubStatus());
        ServiceLevel level;
        try {
            level = in.serviceLevel() == null ? ServiceLevel.INSTANT : ServiceLevel.valueOf(in.serviceLevel());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("serviceLevel", "unknown service level " + in.serviceLevel());
        }
        TenantHub th = hub(tenantId);
        Instant now = clock.instant();
        synchronized (th) {
            if (th.orders.containsKey(in.endToEndId())) {
                throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed",
                        "The hub already holds an order with this end-to-end id.");
            }
            Order o = Order.injected(in.endToEndId(), nextReference(th), in.amount(), level, status,
                    in.businessDate() == null ? businessDate(now) : in.businessDate(), in.settlementCycle(), now);
            th.orders.put(in.endToEndId(), o);
            return o.hubReference;
        }
    }

    // ---- time and tracking (#353) ---------------------------------------------------------------------------------------

    @Override
    public ClockMove advanceClock(String tenantId, Duration by) {
        if (!(clock instanceof AdvanceableClock movable)) {
            throw new ProblemException(409, "CLOCK_NOT_MOVABLE", "Clock not movable", "This hub's clock cannot be moved.");
        }
        if (by == null || by.compareTo(Duration.ofSeconds(1)) < 0 || by.compareTo(Duration.ofDays(31)) > 0) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "durationSeconds must be between 1 and 2678400.");
        }
        try {
            core.advanceClock(tenantId, by); // first: if the core cannot be moved, nothing moves
        } catch (RuntimeException e) {
            LOG.warn("simulated hub could not move the core's clock: {}", e.toString());
            throw ProblemException.unavailable("CORE_UNAVAILABLE", "The simulated core could not be reached; no clock was moved.");
        }
        Instant now = movable.advance(by);
        int ran = 0;
        for (String tenant : List.copyOf(tenants.keySet())) {
            ran += runDueTracking(tenant);
        }
        return new ClockMove(now, businessDate(now), ran);
    }

    private LocalDate businessDate(Instant at) {
        return LocalDate.ofInstant(at, props.zone());
    }

    /** Called with the hub's lock held when a SWIFT order reaches ACSP: queues its tracking steps. True when it queued any. */
    private boolean beginTracking(TenantHub th, Order o, Instant now) {
        if (!props.tracking().enabled() || o.serviceLevel != ServiceLevel.SWIFT || o.trackingBegun) {
            return false;
        }
        o.trackingBegun = true;
        List<SimulatedHubProperties.TrackStep> steps = props.tracking().steps();
        for (int i = 0; i < steps.size(); i++) {
            SimulatedHubProperties.TrackStep cfg = steps.get(i);
            String bic = i == steps.size() - 1 && o.creditorBic != null ? o.creditorBic : cfg.agentBic();
            String name = i == steps.size() - 1 && o.creditorBic != null ? null : cfg.agentName();
            if (bic == null && name == null && i == 0 && props.ownBankCode() != null
                    && props.ownBankCode().matches("[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?")) {
                bic = props.ownBankCode(); // the first agent is this bank, when its code is a BIC
            }
            if (bic != null && !bic.matches("[A-Z]{6}[A-Z0-9]{2}([A-Z0-9]{3})?")) {
                bic = null; // a creditor BIC the contract would refuse is not echoed
            }
            th.tracking.add(new TrackingTask(now.plus(cfg.after()), ++th.trackingSeq, o,
                    new TrackingStep(cfg.step(), bic, name, i + 1, null)));
        }
        return true;
    }

    /**
     * Runs every tracking step that is due on the hub's clock, in order of its due time and then of its sequence, and reports each
     * as {@code trackedAt} its due time. One thread at a time per tenant, so the steps of a tenant leave in order. Returns how
     * many ran.
     */
    private int runDueTracking(String tenantId) {
        TenantHub th = tenants.get(tenantId);
        if (th == null) {
            return 0;
        }
        int ran = 0;
        synchronized (th.trackingTurn) {
            while (true) {
                TrackingTask task;
                boolean push;
                TrackingStep step;
                Order o;
                synchronized (th) {
                    task = th.tracking.peek();
                    if (task == null || task.dueAt.isAfter(clock.instant())) {
                        break;
                    }
                    th.tracking.poll();
                    o = task.order;
                    if (th.orders.get(o.endToEndId) != o) {
                        continue; // reset meanwhile
                    }
                    step = new TrackingStep(task.step.step(), task.step.agentBic(), task.step.agentName(), task.step.sequence(), task.dueAt);
                    o.lastTracking = step;
                    push = th.push;
                }
                ran++;
                if (push) {
                    TrackingUpdate update = new TrackingUpdate("trk-" + o.hubReference + "-" + step.sequence(), o.endToEndId,
                            o.hubReference, step);
                    deliver(() -> inbound.get().receive(tenantId, update));
                    if (o.script.scenario() == Scenario.DUPLICATE_STATUS) {
                        deliver(() -> inbound.get().receive(tenantId, update)); // same hub message id, sent twice
                    }
                }
            }
        }
        return ran;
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
            if (in.fxQuoteId() != null) {
                Quote q = th.quotes.get(in.fxQuoteId());
                if (q != null && q.consumedBy != null && !q.consumedBy.equals(in.endToEndId())) {
                    LOG.info("simulated hub dropped {}: its FX quote went to another order while it was on the way", in.endToEndId());
                    return;
                }
            }
            order = new Order(in, nextReference(th), now, script, businessDate(now), in.amount(), onUsAccount(th, in));
            consume(th, in);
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
        boolean startTracking;
        synchronized (th) {
            if (th.orders.get(o.endToEndId) != o) {
                return; // reset meanwhile
            }
            startTracking = s.status == HubStatus.ACSP && !o.status.isFinal() && beginTracking(th, o, now);
            settles = !o.status.isFinal() && s.status == HubStatus.ACSC; // only the first move to ACSC debits
            consumeHold = th.consumesHold && o.holdReference != null;
            if (settles && o.onUsCreditorAccountId != null && core != SimulatedCoreLink.OFF) {
                // A book transfer settles only once both legs are booked (#602); a second ACSC while it books changes nothing.
                if (!o.settling && !o.unbooked) {
                    o.settling = true;
                    String holdId = consumeHold ? o.holdReference : null;
                    later(Duration.ZERO, () -> settleBookTransfer(tenantId, o, s, holdId, 1));
                }
                return;
            }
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
            deliver(() -> core.debit(tenantId, o.debtorAccountId, o.debitAmount, o.hubReference, holdId,
                    new SimulatedCoreLink.EntryDetail("PAYMENT", o.creditorName, o.endToEndId)));
        }
        pushStatus(tenantId, message, s, push);
        if (startTracking) {
            runDueTracking(tenantId); // SENT is due at once; the later steps wait for the clock
        }
    }

    /**
     * Books both legs of a book transfer under the hub reference, the debit on the debtor and then the credit on the creditor, and
     * only then moves the order to ACSC and sends the status (#602). A retry replays a booked leg and books the other. When a leg
     * still fails after the last attempt the order is left at its last status, never final, and counted as unbooked: the bank's
     * status checks then mark the payment UNKNOWN and open a repair case, so a debit-only transfer never ends as settled.
     */
    private void settleBookTransfer(String tenantId, Order o, Step s, String holdId, int attempt) {
        TenantHub th = hub(tenantId);
        try {
            core.debit(tenantId, o.debtorAccountId, o.debitAmount, o.hubReference, holdId,
                    new SimulatedCoreLink.EntryDetail("PAYMENT", o.creditorName, o.endToEndId));
            core.credit(tenantId, o.onUsCreditorAccountId, o.debitAmount, o.hubReference,
                    new SimulatedCoreLink.EntryDetail("CREDIT", o.debtorName, o.endToEndId));
        } catch (RuntimeException e) {
            if (attempt < PUSH_ATTEMPTS) {
                scheduler.schedule(() -> settleBookTransfer(tenantId, o, s, holdId, attempt + 1), props.stepDelay().toMillis(),
                        TimeUnit.MILLISECONDS);
                return;
            }
            synchronized (th) {
                o.settling = false;
                o.unbooked = true;
            }
            LOG.error("simulated hub could not book both legs of book transfer {} ({}) after {} attempts: {}; left unsettled for repair",
                    o.endToEndId, o.hubReference, attempt, e.toString());
            return;
        }
        HubMessage message;
        boolean push;
        synchronized (th) {
            o.settling = false;
            if (th.orders.get(o.endToEndId) != o || o.status.isFinal()) {
                return; // reset meanwhile
            }
            Instant now = clock.instant();
            o.set(HubStatus.ACSC, s.iso, now);
            message = HubMessage.status(nextMessageId(), o.endToEndId, o.hubReference, HubStatus.ACSC, s.iso, o.sequence, now);
            push = s.push && th.push;
        }
        pushStatus(tenantId, message, s, push);
    }

    private void pushStatus(String tenantId, HubMessage message, Step s, boolean push) {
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
        // The money comes back: the core is credited once, keyed by the return reference. A book transfer first takes it back from
        // the creditor account under the same reference, so both legs are reversed.
        deliver(() -> {
            if (o.onUsCreditorAccountId != null) {
                core.debit(tenantId, o.onUsCreditorAccountId, o.debitAmount, message.returnReference(), null,
                        new SimulatedCoreLink.EntryDetail("RETURN", o.debtorName, o.endToEndId));
            }
            core.credit(tenantId, o.debtorAccountId, o.debitAmount, message.returnReference(),
                    new SimulatedCoreLink.EntryDetail("RETURN", o.creditorName, o.endToEndId));
        });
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
        long trackingSeq;
        final Map<String, Quote> quotes = new HashMap<>();
        /** What each proxy lookup id this hub handed out resolved to (#602). */
        final Map<String, ResolvedProxy> lookups = new HashMap<>();
        /** Tracking steps not yet due, earliest first; they run when the hub's clock passes them (#353). */
        final PriorityQueue<TrackingTask> tracking = new PriorityQueue<>(
                Comparator.comparing(TrackingTask::dueAt).thenComparingLong(TrackingTask::seq));
        /** Held while this tenant's due steps are delivered, so they leave in order. */
        final Object trackingTurn = new Object();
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

    /** A proxy lookup the hub answered: the bank holding the proxy and, for a registration at this bank, its account. */
    private record ResolvedProxy(String bankCode, String accountId, Instant expiresAt) {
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
        final String creditorName;
        final Plan script;
        final String uetr;
        final ServiceLevel serviceLevel;
        final LocalDate businessDate;
        /** What the debtor's account is debited: the quote's total for an overseas payment, else {@code amount}. */
        final Money debitAmount;
        final String creditorBic;
        /** The creditor account of a book transfer inside this bank (#591), credited at ACSC; null for any other order. */
        final String onUsCreditorAccountId;
        final String debtorName;
        /** A book transfer whose legs are being booked before it settles (#602). */
        boolean settling;
        /** A book transfer whose legs could not all be booked; it is never settled by the hub (#602). */
        boolean unbooked;
        /** The cycle named by an injected order; null otherwise. */
        final String settlementCycle;
        boolean trackingBegun;
        TrackingStep lastTracking;
        final Map<String, RecallView> recalls = new HashMap<>();
        HubStatus ackStatus = HubStatus.ACTC;
        HubStatus status = HubStatus.ACTC;
        String isoReasonCode;
        long sequence = 1;
        Instant statusAt;

        Order(PaymentInstruction in, String hubReference, Instant now, Plan script, LocalDate businessDate, Money debitAmount,
              String onUsCreditorAccountId) {
            this.onUsCreditorAccountId = onUsCreditorAccountId;
            this.debtorName = in.debtorName();
            this.uetr = in.uetr();
            this.serviceLevel = in.serviceLevel();
            this.businessDate = businessDate;
            this.debitAmount = debitAmount;
            this.creditorBic = in.creditor() == null ? null : in.creditor().bic();
            this.settlementCycle = null;
            this.paymentId = in.paymentId();
            this.endToEndId = in.endToEndId();
            this.hubReference = hubReference;
            this.amount = in.amount();
            this.acknowledgedAt = now;
            this.holdReference = in.holdReference();
            this.debtorAccountId = in.debtorAccountId();
            this.creditorName = in.creditor() == null ? null : in.creditor().name();
            this.statusAt = now;
            this.script = script;
        }

        private Order(String endToEndId, String hubReference, Money amount, ServiceLevel level, HubStatus status,
                       LocalDate businessDate, String settlementCycle, Instant now) {
            this.paymentId = "injected:" + endToEndId;
            this.endToEndId = endToEndId;
            this.hubReference = hubReference;
            this.amount = amount;
            this.debitAmount = amount;
            this.acknowledgedAt = now;
            this.holdReference = null;
            this.debtorAccountId = null;
            this.creditorName = null;
            this.creditorBic = null;
            this.onUsCreditorAccountId = null;
            this.debtorName = null;
            this.uetr = null;
            this.serviceLevel = level;
            this.businessDate = businessDate;
            this.settlementCycle = settlementCycle;
            this.script = Plan.settle(endToEndId);
            this.status = status;
            this.ackStatus = status;
            this.statusAt = now;
        }

        /** An order the ACL never forwarded, at the hub's status; nothing follows it. */
        static Order injected(String endToEndId, String hubReference, Money amount, ServiceLevel level, HubStatus status,
                              LocalDate businessDate, String settlementCycle, Instant now) {
            return new Order(endToEndId, hubReference, amount, level, status, businessDate, settlementCycle, now);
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

    /**
     * One firm quote the hub gave; it is valid until {@code expiresAt} on the hub's clock, for one customer, one debit account and
     * one amount, and for one order only: {@code consumedBy} is the end-to-end id of the order that took it.
     */
    private static final class Quote {
        final String id;
        final ServiceLevel serviceLevel;
        final Money amount;
        final String debitCurrency;
        final String customerId;
        final String debtorAccountId;
        final BigDecimal rate;
        final Instant expiresAt;
        final List<FxFeeOption> options;
        String consumedBy;

        Quote(String id, ServiceLevel serviceLevel, Money amount, String debitCurrency, String customerId, String debtorAccountId,
              BigDecimal rate, Instant expiresAt, List<FxFeeOption> options) {
            this.id = id;
            this.serviceLevel = serviceLevel;
            this.amount = amount;
            this.debitCurrency = debitCurrency;
            this.customerId = customerId;
            this.debtorAccountId = debtorAccountId;
            this.rate = rate;
            this.expiresAt = expiresAt;
            this.options = options;
        }

        /**
         * The quote was taken for this payment: same service level, same amount and so the same corridor, the same debit account
         * (which fixes the debit currency) and the same customer. A payment that names no customer never matches.
         */
        boolean matches(PaymentInstruction in) {
            return serviceLevel == in.serviceLevel() && amount.equals(in.amount()) && debtorAccountId.equals(in.debtorAccountId())
                    && customerId.equals(in.customerId());
        }

        /** The debit for the order's charge bearer: DEBT is OUR, CRED is BEN, SHAR (and none) is SHA; the cheapest option if the quote has no such one. */
        Money total(String chargeBearer) {
            String want = chargeBearer == null ? "SHA" : switch (chargeBearer) {
                case "DEBT" -> "OUR";
                case "CRED" -> "BEN";
                default -> "SHA";
            };
            return options.stream().filter(o -> o.chargeBearer().equals(want)).findFirst()
                    .orElseGet(() -> options.get(0)).total();
        }
    }

    private record TrackingTask(Instant dueAt, long seq, Order order, TrackingStep step) {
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
