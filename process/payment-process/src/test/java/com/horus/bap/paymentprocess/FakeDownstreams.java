package com.horus.bap.paymentprocess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.AccountFactsGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort.ScreeningStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stands in for payments (with a simulated payment hub behind Payment Order v2), the account reads and the customer service: in memory,
 * idempotent on the key, and records every call except the reads of the hub wait.
 */
class FakeDownstreams implements PaymentsGateway, AccountFactsGateway, AccountDirectory, CustomerGateway, OrdersV2Gateway,
        com.horus.bap.paymentprocess.application.port.out.DuplicateLookup,
        com.horus.bap.paymentprocess.application.port.out.ScreeningPort,
        com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway,
        com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink {

    /** What the simulated hub does with a submitted order. */
    enum Hub { SETTLE, REJECT_AC04, REJECT_BE01, REJECT_AM14, LOST_STATUS, PENDING_THEN_ACCEPT, SILENT, UNAVAILABLE }

    /** A Payment Order v2 as the fake payments service keeps it. */
    static final class V2 {
        String status = "INITIATED";
        boolean hubPending;
        Instant submittedAt;
        String reasonCode;
        String iso;
        int reads;
        Money total;
        Instant validUntil;
    }

    static final String EVERYDAY = "100-200001-1";
    static final String SAVINGS = "100-200002-9";

    final List<String> calls = new ArrayList<>();
    /** The rule decisions payments holds for the trace, one per payment and decision key (#329). */
    final Map<String, com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord> ruleDecisions = new java.util.LinkedHashMap<>();
    volatile boolean ruleDecisionsDown;

    /** How many times each payment was submitted to the hub, keyed by payment id. */
    final Map<String, Integer> hubSubmissions = new HashMap<>();
    final Map<String, Object> byKey = new HashMap<>();
    final Map<String, Money> orderAmount = new HashMap<>();
    long everydayBalanceMinor = 500_000;
    boolean forcePartySuspended;
    Hub hub = Hub.SETTLE;
    boolean limitExceeded;
    final Map<String, V2> v2 = new HashMap<>();

    synchronized void reset() {
        calls.clear();
        ruleDecisions.clear();
        ruleDecisionsDown = false;
        orders.clear();
        screeningAnswer = ScreeningStatus.CLEAR;
        screeningDown = false;
        proxyRegisteredName = "Tan Wei Ming";
        proxyLookupParty = "C-1001";
        proxyLookupStatus = "CONFIRMED";
        exemptionAuditDown = false;
        exemptionAudits.clear();
        segment = "PRESTIGE";
        screened.clear();
        limitChannels.clear();
        limitTypes.clear();
        limitCaps.clear();
        limitPositions.clear();
        limitsUnknown = false;
        reserveRefusal = null;
        hubSubmissions.clear();
        byKey.clear();
        orderAmount.clear();
        everydayBalanceMinor = 500_000;
        forcePartySuspended = false;
        hub = Hub.SETTLE;
        limitExceeded = false;
        newPayees.clear();
        payeeOwners.clear();
        v2.clear();
        signedWith.clear();
        iamDown = false;
        validUntilIn = null;
        movedBeforeExpire = null;
        requestedAt = null;
        expiredAt = null;
        duplicateOf = null;
    }

    @Override
    public Optional<OwnedAccount> ownedAccount(String tenantId, String customerId, String accountId) {
        return EVERYDAY.equals(accountId) || SAVINGS.equals(accountId) ? Optional.of(new OwnedAccount(accountId, "SGD"))
                : Optional.empty();
    }

    @Override
    public synchronized Optional<AccountFacts> accountFacts(String tenantId, String accountId) {
        calls.add("accountFacts");
        if ("100-300004-9".equals(accountId)) {
            return Optional.of(new AccountFacts(accountId, "C-1004", "SGD", "FROZEN", "EVERYDAY", List.of("LEGAL_HOLD")));
        }
        if (SAVINGS.equals(accountId)) {
            return Optional.of(new AccountFacts(accountId, "C-1001", "SGD", "ACTIVE", "SAVINGS", List.of()));
        }
        return Optional.of(new AccountFacts(accountId, "C-1001", "SGD", "ACTIVE", "EVERYDAY", List.of()));
    }

    @Override
    public synchronized Optional<PartyFacts> partyFacts(String tenantId, String partyId) {
        calls.add("partyFacts");
        String status = forcePartySuspended ? "SUSPENDED" : "ACTIVE";
        return Optional.of(new PartyFacts(partyId, "Satish Kumar", status, "CURRENT", segment, false, "PWA"));
    }

    /** Saved payees the customer record still shows as new (never paid with step-up); any other payee is established. */
    final java.util.Set<String> newPayees = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Payees owned by someone other than the asking customer; any other payee belongs to the asker. */
    final java.util.Map<String, String> payeeOwners = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public synchronized Optional<PayeeFacts> payeeFacts(String tenantId, String partyId, String payeeId) {
        calls.add("payeeFacts");
        return Optional.of(new PayeeFacts(payeeId, payeeOwners.getOrDefault(payeeId, partyId), newPayees.contains(payeeId)));
    }

    @Override
    public synchronized AccountRelationship accountRelationship(String tenantId, String partyId, String accountId) {
        calls.add("accountRelationship");
        return new AccountRelationship(partyId, accountId, true, "OWNER", "SINGLE", true);
    }

    @Override
    public synchronized SentAlert sendAlert(String tenantId, String key, AlertCommand command) {
        if (byKey.containsKey(key)) {
            return (SentAlert) byKey.get(key);
        }
        calls.add("sendAlert");
        SentAlert alert = new SentAlert("alt_" + command.reference(), "SENT");
        byKey.put(key, alert);
        return alert;
    }

    @Override
    public synchronized ProxyConfirmResult confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId) {
        calls.add("confirmProxyLookup");
        return new ProxyConfirmResult.Confirmed(new ProxyLookup(lookupId, "C-1001", "S***", "CONFIRMED"));
    }

    @Override
    public synchronized Optional<FastParticipant> fastParticipant(String tenantId, String bankCode) {
        calls.add("fastParticipant");
        if ("HORUSSGSG".equals(bankCode)) {
            // The own bank's participant record as payments V12 seeds it: the core's account ids (100-300001-5) are valid.
            return Optional.of(new FastParticipant("HORUSSGSG", "Horus Digital Bank", "HORUSSGSG",
                    "^(acc_[0-9A-Z]{26}|[0-9]{10,14}|[0-9]{3}-[0-9]{6}-[0-9])$", 10, 30, true));
        }
        if ("DBSSSGSG".equals(bankCode)) {
            return Optional.of(new FastParticipant("DBSSSGSG", "DBS Bank Ltd", "DBSSSGSG", "^[0-9]{10}$", 10, 10, true));
        }
        return Optional.empty();
    }

    @Override
    public synchronized Optional<Biller> biller(String tenantId, String billerCode) {
        calls.add("biller");
        if ("SP-SERVICES".equals(billerCode)) {
            return Optional.of(new Biller("SP-SERVICES", "SP Services Ltd", "ONUS", SAVINGS, "HORUSSGSG", "^[0-9]{10}$", "ACTIVE"));
        }
        return Optional.empty();
    }

    /** The registered name payments holds for any proxy or QR lookup; null means the hub gave none. */
    volatile String proxyRegisteredName = "Tan Wei Ming";

    /** The customer, state and life of the lookup payments holds; the default is a confirmed lookup of the paying customer. */
    volatile String proxyLookupParty = "C-1001";
    volatile String proxyLookupStatus = "CONFIRMED";
    volatile java.time.Instant proxyLookupExpiresAt = java.time.Instant.now().plus(java.time.Duration.ofDays(1));

    @Override
    public synchronized Optional<ProxyRegisteredName> proxyRegisteredName(String tenantId, String lookupId) {
        calls.add("proxyRegisteredName");
        return Optional.of(new ProxyRegisteredName(lookupId, tenantId, proxyLookupParty, proxyLookupStatus, proxyLookupExpiresAt, proxyRegisteredName));
    }

    // ---- Payment Order v2 and the simulated hub --------------------------------------------------------------------

    private OrdersV2Gateway.Order view(String paymentId, V2 o) {
        return new OrdersV2Gateway.Order(paymentId, o.status, o.hubPending, o.submittedAt == null ? null : "ACKNOWLEDGED",
                o.submittedAt, o.reasonCode, null, o.iso, o.total, o.validUntil);
    }

    private V2 order(String paymentId) {
        V2 o = v2.get(paymentId);
        if (o == null) {
            throw new IllegalStateException("no order " + paymentId);
        }
        return o;
    }

    public final Map<String, OrdersV2Gateway.NewOrder> orders = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
        if (v2.containsKey(o.paymentId())) {
            return view(o.paymentId(), v2.get(o.paymentId()));
        }
        calls.add("createOrder");
        orders.put(o.paymentId(), o);
        Money total = o.amount();
        for (Money earlier : orderAmount.values()) {
            total = total.plus(earlier);
        }
        orderAmount.put(o.paymentId(), o.amount());
        V2 created = new V2();
        created.total = total;
        // payments holds an order for a later date SCHEDULED; the test says when its day came (#311)
        if (o.schedule() != null && o.schedule().executionDate() != null) {
            created.status = "SCHEDULED";
        }
        v2.put(o.paymentId(), created);
        return view(o.paymentId(), created);
    }

    @Override
    public synchronized OrdersV2Gateway.Order get(String tenantId, String paymentId) {
        V2 o = order(paymentId);
        o.reads++;
        if (o.submittedAt != null) {
            switch (hub) {
                case SETTLE -> o.status = "SETTLED";
                case PENDING_THEN_ACCEPT -> {
                    if (o.reads >= 2) {
                        o.hubPending = false;
                        o.status = "SETTLED";
                    }
                }
                default -> {
                }
            }
        }
        return view(paymentId, o);
    }

    /** What payments does on the day of a scheduled order: SCHEDULED to INITIATED. The test then sends the event it would publish. */
    synchronized void activate(String paymentId) {
        order(paymentId).status = "INITIATED";
    }

    @Override
    public synchronized OrdersV2Gateway.Order validate(String tenantId, String key, String paymentId) {
        calls.add("validateOrder");
        V2 o = order(paymentId);
        o.status = "VALIDATED";
        return view(paymentId, o);
    }

    @Override
    public synchronized OrdersV2Gateway.Order reject(String tenantId, String key, String paymentId, String reasonCode,
                                                     String reasonMessage) {
        calls.add("rejectOrder");
        orderAmount.remove(paymentId);
        V2 o = order(paymentId);
        o.status = "REJECTED";
        o.reasonCode = reasonCode;
        return view(paymentId, o);
    }

    /** What the screening answers (#305); clear unless a test says otherwise. Not in {@code calls}, so the exact call lists stay as they are. */
    volatile ScreeningStatus screeningAnswer = ScreeningStatus.CLEAR;
    volatile boolean screeningDown;

    /** The customer's segment on the customer record (#309): the limit step reads it from there. */
    volatile String segment = "PRESTIGE";

    /** The exemption audit records payments would hold (D-110), by payment id; not in {@code calls}. Idempotent per payment. */
    final java.util.Map<String, List<String>> exemptionAudits = new java.util.concurrent.ConcurrentHashMap<>();
    volatile boolean exemptionAuditDown;

    @Override
    public void record(String tenantId, String idempotencyKey, String paymentId, String customerId, String debtorAccountId,
                       String creditorAccountId) {
        if (exemptionAuditDown) {
            throw new IllegalStateException("payments is down");
        }
        exemptionAudits.putIfAbsent(paymentId, List.of(customerId, debtorAccountId, creditorAccountId));
    }
    final List<String> screened = new ArrayList<>();

    @Override
    public ScreeningDecision screen(String tenantId, String idempotencyKey, ScreeningRequest request) {
        synchronized (this) {
            screened.add(request.counterpartyName());
        }
        if (screeningDown) {
            throw new IllegalStateException("screening is down");
        }
        return new ScreeningDecision(screeningAnswer, "scr-1", null, 0, Instant.now(), null, null);
    }

    @Override
    public synchronized OrdersV2Gateway.Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId) {
        calls.add("holdForReview");
        V2 o = order(paymentId);
        o.status = "PENDING_REVIEW";
        return view(paymentId, o);
    }

    @Override
    public synchronized OrdersV2Gateway.Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId) {
        calls.add("blockOrder");
        orderAmount.remove(paymentId);
        V2 o = order(paymentId);
        o.status = "BLOCKED";
        o.reasonCode = "PAYMENT_BLOCKED";
        return view(paymentId, o);
    }

    /** When set, payments finds this earlier payment for every order (#303); the window each lookup asked for is kept (not in {@code calls}, so the existing exact call lists stay as they are). */
    Earlier duplicateOf;

    @Override
    public synchronized Optional<Earlier> find(String tenantId, String paymentId) {
        return Optional.ofNullable(duplicateOf);
    }

    /** Tokens payments (stood in here) hands to iam: {@code sut_valid} signs, {@code sut_other} is refused as another amount. */
    final List<String> signedWith = new ArrayList<>();
    boolean iamDown;
    /** When set, payments states an order deadline this long after the order enters PENDING_AUTH (D-083). */
    java.time.Duration validUntilIn;
    /** When set, payments moved the order to this status on its own just before the process asks to expire it. */
    String movedBeforeExpire;
    Instant requestedAt;
    Instant expiredAt;

    @Override
    public synchronized Outcome requestAuthorisation(String tenantId, String key, String paymentId) {
        calls.add("requestAuthorisation");
        order(paymentId).status = "PENDING_AUTH";
        requestedAt = Instant.now();
        if (validUntilIn != null) {
            order(paymentId).validUntil = requestedAt.plus(validUntilIn);
        }
        return new Done(view(paymentId, order(paymentId)));
    }

    @Override
    public synchronized Outcome sign(String tenantId, String key, String paymentId, String stepUpToken) {
        calls.add("sign");
        signedWith.add(stepUpToken);
        if (iamDown) {
            throw new DownstreamUnavailableException("payments answered 503", null);
        }
        V2 o = order(paymentId);
        if (!"PENDING_AUTH".equals(o.status)) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "not pending"));
        }
        if (!stepUpToken.startsWith("sut_valid")) {
            return new Refused(new Refusal("STEP_UP_INVALID", "iam refused the token"));
        }
        o.status = "VALIDATED";
        return new Done(view(paymentId, o));
    }

    @Override
    public synchronized Outcome expire(String tenantId, String key, String paymentId) {
        calls.add("expire");
        expiredAt = Instant.now();
        V2 o = order(paymentId);
        if (movedBeforeExpire != null) {
            o.status = movedBeforeExpire;
        }
        if (!"PENDING_AUTH".equals(o.status)) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "not pending"));
        }
        orderAmount.remove(paymentId);
        o.status = "EXPIRED";
        return new Done(view(paymentId, o));
    }

    @Override
    public synchronized Outcome authorise(String tenantId, String key, String paymentId, String limitReservationId) {
        calls.add("authorise");
        V2 o = order(paymentId);
        if (orderAmount.get(paymentId).minorUnits() > everydayBalanceMinor) {
            return new Refused(new Refusal("INSUFFICIENT_FUNDS", "The available balance does not cover the amount."));
        }
        o.status = "AUTHORISED";
        return new Done(view(paymentId, o));
    }

    @Override
    public synchronized OrdersV2Gateway.Order submitToHub(String tenantId, String key, String paymentId) {
        calls.add("submitToHub");
        hubSubmissions.merge(paymentId, 1, Integer::sum);
        if (hub == Hub.UNAVAILABLE) {
            throw new DownstreamUnavailableException("the payment hub is unavailable; nothing was sent", null);
        }
        V2 o = order(paymentId);
        o.submittedAt = Instant.now();
        switch (hub) {
            case REJECT_AC04 -> {
                o.status = "FAILED";
                o.iso = "AC04";
                o.reasonCode = "HUB_REJECTED";
            }
            case REJECT_BE01 -> {
                // payment-hub-acl maps BE01 to NAME_MISMATCH; payments keeps that canonical code beside the ISO one.
                o.status = "FAILED";
                o.iso = "BE01";
                o.reasonCode = "NAME_MISMATCH";
            }
            case REJECT_AM14 -> {
                // payment-hub-acl maps AM14 to LIMIT_EXCEEDED: the hub's own limit, which nothing here knows.
                o.status = "FAILED";
                o.iso = "AM14";
                o.reasonCode = "LIMIT_EXCEEDED";
            }
            case PENDING_THEN_ACCEPT -> {
                o.status = "ROUTED";
                o.hubPending = true;
            }
            case LOST_STATUS -> o.status = "SENT";
            default -> o.status = "ROUTED";
        }
        return view(paymentId, o);
    }

    synchronized int hubSubmissionsOf(String paymentId) {
        return hubSubmissions.getOrDefault(paymentId, 0);
    }

    @Override
    public synchronized OrdersV2Gateway.Order queryHubStatus(String tenantId, String key, String paymentId) {
        calls.add("hubQuery");
        V2 o = order(paymentId);
        if (hub == Hub.LOST_STATUS) {
            o.status = "SETTLED";
        }
        return view(paymentId, o);
    }

    @Override
    public synchronized Outcome markStatusUnknown(String tenantId, String key, String paymentId) {
        calls.add("markUnknown");
        V2 o = order(paymentId);
        if (o.hubPending) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "pending at the hub"));
        }
        o.status = "UNKNOWN";
        return new Done(view(paymentId, o));
    }

    /** The limit type each reservation named, in order: payments counts and caps by it, so the wrong type skips the right limit. */
    public final java.util.List<String> limitTypes = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** What payments would enforce per limit type (the customer's own limit or a bank cap, whichever is lower); absent means none. */
    public final Map<String, Money> limitCaps = new java.util.concurrent.ConcurrentHashMap<>();

    /** The channel each limit reservation carried, in order; empty text when none. */
    public final java.util.List<String> limitChannels = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public synchronized Reservation reserveLimit(String tenantId, String key, String partyId, String limitType, String paymentId,
                                                 Money amount, Money limit, String channel) {
        calls.add("reserveLimit");
        limitChannels.add(channel == null ? "" : channel);
        limitTypes.add(limitType);
        if (reserveRefusal != null) {
            return reserveRefusal;
        }
        Money cap = limitCaps.get(limitType);
        if (cap != null && amount.minorUnits() > cap.minorUnits()) {
            return new Exceeded("LIMIT_EXCEEDED", "Over the limit for " + limitType);
        }
        return limitExceeded ? new Exceeded("LIMIT_EXCEEDED", "Daily limit reached") : new Reserved("lim_" + paymentId.substring(4));
    }

    /**
     * What payments says about the limits behind a refusal (#628); without one, the cap of {@link #limitCaps} as the customer's own limit and
     * nothing used. Not in {@code calls}, so the exact call lists stay as they are.
     */
    public final Map<String, com.horus.bap.paymentprocess.domain.model.LimitPosition> limitPositions = new java.util.concurrent.ConcurrentHashMap<>();
    /** When set, the refusal every reservation gets. */
    volatile Exceeded reserveRefusal;
    /** When set, payments cannot say which limits apply. */
    public volatile boolean limitsUnknown;

    @Override
    public Optional<com.horus.bap.paymentprocess.domain.model.LimitPosition> limitPosition(String tenantId, String partyId, String limitType,
                                                                                         String currency, String channel) {
        return limitsUnknown ? Optional.empty() : Optional.of(limitPositions.getOrDefault(limitType,
                new com.horus.bap.paymentprocess.domain.model.LimitPosition(Money.zero(currency), null, null, limitCaps.get(limitType))));
    }

    @Override
    public synchronized void releaseLimit(String tenantId, String key, String reservationKey) {
        calls.add("releaseLimit");
    }

    @Override
    public synchronized void post(com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord d) {
        if (ruleDecisionsDown) {
            throw new DownstreamUnavailableException("payments is down", null);
        }
        ruleDecisions.putIfAbsent(d.paymentId() + "|" + d.decisionKey(), d);
    }

    /** The decisions held for one payment, in the order they were decided. */
    synchronized List<com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord> ruleDecisionsOf(String paymentId) {
        return ruleDecisions.values().stream().filter(d -> d.paymentId().equals(paymentId))
                .sorted(java.util.Comparator.comparing(com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord::decidedAt)).toList();
    }
}
