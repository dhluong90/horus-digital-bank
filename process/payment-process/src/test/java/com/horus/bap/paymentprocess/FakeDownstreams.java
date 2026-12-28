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
 * idempotent on the key, and records every call except the reads of the hub wait. An order moves only as the state table of payments
 * allows: any other transition is the 409 payments answers, and a repeated key is answered with the order as it is.
 */
class FakeDownstreams implements PaymentsGateway, AccountFactsGateway, AccountDirectory, CustomerGateway, OrdersV2Gateway,
        com.horus.bap.paymentprocess.application.port.out.DuplicateLookup,
        com.horus.bap.paymentprocess.application.port.out.PaymentStops,
        com.horus.bap.paymentprocess.application.port.out.ScreeningPort,
        com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway,
        com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink {

    /** What the simulated hub does with a submitted order. */
    enum Hub { SETTLE, REJECT_AC04, REJECT_BE01, REJECT_AM14, LOST_STATUS, PENDING_UNTIL_ACCEPTED, SILENT, UNAVAILABLE }

    /** A Payment Order v2 as the fake payments service keeps it. */
    static final class V2 {
        String status = "INITIATED";
        boolean hubPending;
        Instant submittedAt;
        String reasonCode;
        String reasonMessage;
        String iso;
        int reads;
        Money total;
        Money amount;
        Instant validUntil;
        Instant holdEndsAt;
        boolean askedAhead;
    }

    static final String EVERYDAY = "100-200001-1";
    static final String SAVINGS = "100-200002-9";

    final List<String> calls = new ArrayList<>();
    /** Orders held by a caller that said it waits for the decision (#676). */
    final java.util.Set<String> waitingHolds = new java.util.HashSet<>();
    /** The rule decisions payments holds for the trace, one per payment and decision key (#329). */
    final Map<String, com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord> ruleDecisions = new java.util.LinkedHashMap<>();
    volatile boolean ruleDecisionsDown;

    /** How many times each payment was submitted to the hub, keyed by payment id. */
    final Map<String, Integer> hubSubmissions = new HashMap<>();
    final Map<String, Object> byKey = new HashMap<>();
    final Map<String, Money> orderAmount = new HashMap<>();
    long everydayBalanceMinor = 500_000;
    volatile boolean forcePartySuspended;
    /** How often customer does not answer before it does, and how often it was asked. */
    final java.util.concurrent.atomic.AtomicInteger partyOutages = new java.util.concurrent.atomic.AtomicInteger();
    final java.util.concurrent.atomic.AtomicInteger partyReads = new java.util.concurrent.atomic.AtomicInteger();
    Hub hub = Hub.SETTLE;
    boolean limitExceeded;
    final Map<String, V2> v2 = new HashMap<>();

    synchronized void reset() {
        calls.clear();
        waitingHolds.clear();
        ruleDecisions.clear();
        ruleDecisionsDown = false;
        orders.clear();
        screeningAnswer = ScreeningStatus.CLEAR;
        screeningDown = false;
        applied.clear();
        accountStatuses.clear();
        suspendedTypes.clear();
        partyStop = null;
        paymentsDown = false;
        holdFor = java.time.Duration.ofHours(24);
        clock = java.time.Clock.systemUTC();
        orderReads.clear();
        releasedBeforeExpiry = false;
        rateExpired = false;
        internalReasons.clear();
        proxyLookupExpiresAt = Instant.now().plus(java.time.Duration.ofDays(1));
        proxyRegisteredName = "Tan Wei Ming";
        proxyLookupParty = "C-1001";
        proxyLookupStatus = "CONFIRMED";
        proxyRenewable = null;
        proxyRenewalRefused = false;
        lostSubmitAnswers = 0;
        exemptionAuditDown = false;
        exemptionAudits.clear();
        segment = "PRESTIGE";
        screened.clear();
        ownBankName = new OwnBankName("Rohan Nair", null);
        ownBankNameDown = false;
        ownBankNameReads.clear();
        proxyScheme = "MOBILE";
        proxyValue = "+6591234567";
        limitChannels.clear();
        limitTypes.clear();
        limitCaps.clear();
        limitPositions.clear();
        limitTypeOf.clear();
        sendCheck = null;
        sendCheckOutages.set(0);
        sendChecks.clear();
        reservationLapsed = false;
        partyOutages.set(0);
        partyReads.set(0);
        pinned.clear();
        alerts.clear();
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
        payeeAccounts.clear();
        savedProxyValue = null;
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
            return Optional.of(new AccountFacts(accountId, "C-1001", "SGD", statusOf(accountId), "SAVINGS", List.of()));
        }
        return Optional.of(new AccountFacts(accountId, "C-1001", "SGD", statusOf(accountId), "EVERYDAY", List.of()));
    }

    /** An account the bank changed while a payment waited; any other account is ACTIVE. */
    final Map<String, String> accountStatuses = new java.util.concurrent.ConcurrentHashMap<>();

    private String statusOf(String accountId) {
        return accountStatuses.getOrDefault(accountId, "ACTIVE");
    }

    @Override
    public synchronized Optional<PartyFacts> partyFacts(String tenantId, String partyId) {
        calls.add("partyFacts");
        partyReads.incrementAndGet();
        if (partyOutages.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new DownstreamUnavailableException("customer is down", null);
        }
        String status = forcePartySuspended ? "SUSPENDED" : "ACTIVE";
        return Optional.of(new PartyFacts(partyId, "Satish Kumar", status, "CURRENT", segment, false, "PWA"));
    }

    /** A payee the customer saved and already confirmed a payment to: only such a payee is not asked for the code (D-122). */
    static final String SAVED_PAYEE = "pye_01JD0000000000000000000009";
    /** The same for a PayNow payee; it is saved under the value the lookup names unless a test sets {@link #savedProxyValue}. */
    static final String SAVED_PAYNOW_PAYEE = "pye_01JD0000000000000000000008";
    volatile String savedProxyValue;
    /** The account number and bank code a payee is saved with; any other account payee is saved as 0123456789 at DBS. */
    final Map<String, List<String>> payeeAccounts = new java.util.concurrent.ConcurrentHashMap<>();

    /** Saved payees the customer record still shows as new (never paid with step-up); any other payee is established. */
    final java.util.Set<String> newPayees = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Payees owned by someone other than the asking customer; any other payee belongs to the asker. */
    final java.util.Map<String, String> payeeOwners = new java.util.concurrent.ConcurrentHashMap<>();


    /** What payments answers for the holder of an account at this bank (#744), and how each read was asked: account and what the payee is known as. */
    volatile OwnBankName ownBankName = new OwnBankName("Rohan Nair", null);
    volatile boolean ownBankNameDown;
    final List<String> ownBankNameReads = java.util.Collections.synchronizedList(new ArrayList<>());

    @Override
    public synchronized OwnBankName ownBankName(String tenantId, String customerId, String accountId, KnownAs knownAs) {
        ownBankNameReads.add(tenantId + "/" + customerId + "/" + accountId + "/" + knownAs);
        if (ownBankNameDown) {
            throw new com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException("payments is down", null);
        }
        return ownBankName;
    }

    @Override
    public synchronized Optional<PayeeFacts> payeeFacts(String tenantId, String partyId, String payeeId) {
        calls.add("payeeFacts");
        String owner = payeeOwners.getOrDefault(payeeId, partyId);
        if (SAVED_PAYNOW_PAYEE.equals(payeeId)) {
            return Optional.of(new PayeeFacts(payeeId, owner, newPayees.contains(payeeId), null, null,
                    savedProxyValue == null ? proxyValue : savedProxyValue));
        }
        List<String> account = payeeAccounts.getOrDefault(payeeId, List.of("0123456789", "DBSSSGSG"));
        return Optional.of(new PayeeFacts(payeeId, owner, newPayees.contains(payeeId), account.get(0), account.get(1), null));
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
        alerts.add(command);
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

    /** What payments says about renewing the check of a payment it let go (#701); null is a check that keeps its end. */
    volatile Boolean proxyRenewable;
    /** The payee is not the same any more when payments looks again. */
    volatile boolean proxyRenewalRefused;
    /** How many answers of the submission are lost after payments acted on it. */
    int lostSubmitAnswers;

    @Override
    public synchronized Optional<NameCheck> nameCheck(String tenantId, String lookupId) {
        calls.add("nameCheck");
        return Optional.of(new NameCheck(proxyLookupExpiresAt, proxyRenewable));
    }

    @Override
    public synchronized Optional<ProxyRegisteredName> proxyRegisteredName(String tenantId, String lookupId) {
        calls.add("proxyRegisteredName");
        return Optional.of(new ProxyRegisteredName(lookupId, tenantId, proxyLookupParty, proxyLookupStatus, proxyLookupExpiresAt, proxyRegisteredName));
    }

    /** The payee payments holds for a lookup, as the fraud assessment reads it (#717): a PayNow mobile number unless a test sets another kind. */
    volatile String proxyScheme = "MOBILE";
    volatile String proxyValue = "+6591234567";

    @Override
    public synchronized Optional<ProxyPayee> proxyPayee(String tenantId, String lookupId) {
        calls.add("proxyPayee");
        return Optional.of(new ProxyPayee(lookupId, tenantId, proxyLookupParty, proxyLookupStatus, proxyScheme, proxyValue, null));
    }

    // ---- Payment Order v2 and the simulated hub --------------------------------------------------------------------

    private OrdersV2Gateway.Order view(String paymentId, V2 o) {
        return new OrdersV2Gateway.Order(paymentId, o.status, o.hubPending, o.submittedAt == null ? null : "ACKNOWLEDGED",
                o.submittedAt, o.reasonCode, o.reasonMessage, o.iso, o.total, o.validUntil,
                "PENDING_REVIEW".equals(o.status) ? o.holdEndsAt : null, o.amount);
    }

    private V2 order(String paymentId) {
        V2 o = v2.get(paymentId);
        if (o == null) {
            throw new IllegalStateException("no order " + paymentId);
        }
        return o;
    }

    /** The key of every transition that was made, so a repeat of it changes nothing. */
    private final java.util.Set<String> applied = new java.util.HashSet<>();

    private boolean moved(String key, V2 o, String to, String... from) {
        if (applied.contains(key)) {
            return true;
        }
        if (!List.of(from).contains(o.status)) {
            return false;
        }
        o.status = to;
        applied.add(key);
        return true;
    }

    /** As {@link #moved}, for the calls whose 409 reaches the step as an exception, as the REST adapter throws it. */
    private void move(String key, V2 o, String to, String... from) {
        String before = o.status;
        if (!moved(key, o, to, from)) {
            throw stateConflict(before + " cannot move to " + to);
        }
    }

    private static org.springframework.web.client.HttpClientErrorException stateConflict(String detail) {
        return org.springframework.web.client.HttpClientErrorException.create(org.springframework.http.HttpStatus.CONFLICT, detail,
                new org.springframework.http.HttpHeaders(),
                "{\"code\":\"PAYMENT_STATE_CONFLICT\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.UTF_8);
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
        created.amount = o.amount();
        // payments holds an order for a later date SCHEDULED; the test says when its day came (#311)
        if (o.schedule() != null && o.schedule().executionDate() != null) {
            created.status = "SCHEDULED";
        }
        v2.put(o.paymentId(), created);
        return view(o.paymentId(), created);
    }

    @Override
    public synchronized OrdersV2Gateway.Order get(String tenantId, String paymentId) {
        orderReads.merge(paymentId, 1, Integer::sum);
        if (paymentsDown) {
            throw new DownstreamUnavailableException("payments answered 503", null);
        }
        V2 o = order(paymentId);
        o.reads++;
        if (o.submittedAt != null) {
            switch (hub) {
                case SETTLE -> o.status = "SETTLED";
                default -> {
                }
            }
        }
        return view(paymentId, o);
    }

    /** The customer changes the amount while the order waits for its day (#740). */
    synchronized void changeAmount(String paymentId, Money amount) {
        V2 o = order(paymentId);
        o.total = o.total.minus(o.amount).plus(amount);
        o.amount = amount;
        orderAmount.put(paymentId, amount);
    }

    /** What payments does on the day of a scheduled order: SCHEDULED to INITIATED. The test then sends the event it would publish. */
    synchronized void activate(String paymentId) {
        order(paymentId).status = "INITIATED";
        order(paymentId).askedAhead = false;
    }

    @Override
    public synchronized OrdersV2Gateway.Order validate(String tenantId, String key, String paymentId) {
        calls.add("validateOrder");
        V2 o = order(paymentId);
        move(key, o, "VALIDATED", "INITIATED");
        return view(paymentId, o);
    }

    @Override
    public synchronized OrdersV2Gateway.Order reject(String tenantId, String key, String paymentId, String reasonCode,
                                                     String reasonMessage) {
        calls.add("rejectOrder");
        V2 o = order(paymentId);
        move(key, o, "REJECTED", "SCHEDULED", "INITIATED", "VALIDATED");
        orderAmount.remove(paymentId);
        o.reasonCode = reasonCode;
        return view(paymentId, o);
    }

    @Override
    public synchronized Outcome rejectIfOpen(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        if (!moved(key, order(paymentId), "REJECTED", "SCHEDULED", "INITIATED", "VALIDATED")) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "the order has ended"));
        }
        return new Done(reject(tenantId, key, paymentId, reasonCode, reasonMessage));
    }

    /** The customer cancels a payment that waits for its day; the test then sends the event payments would publish. */
    synchronized void cancel(String paymentId) {
        order(paymentId).status = "REJECTED";
        orderAmount.remove(paymentId);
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
    public synchronized OrdersV2Gateway.Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId, boolean waitsForDecision) {
        calls.add("holdForReview");
        if (waitsForDecision) {
            waitingHolds.add(paymentId);
        }
        V2 o = order(paymentId);
        move(key, o, "PENDING_REVIEW", "VALIDATED");
        if (o.holdEndsAt == null && holdFor != null) { // fixed once; a replay answers the same end
            o.holdEndsAt = clock.instant().plus(holdFor);
        }
        return view(paymentId, o);
    }

    /** The hub accepts an order it had answered as pending. */
    synchronized void hubAccepts(String paymentId) {
        V2 o = order(paymentId);
        o.hubPending = false;
        o.status = "SETTLED";
    }

    /** The status payments holds now, or {@code none} while the order does not exist yet. */
    synchronized String statusOf(String paymentId, String none) {
        V2 o = v2.get(paymentId);
        return o == null ? none : o.status;
    }

    /**
     * An approved decision inside payments lets the order go; false when it comes too late. It is no call of the process: the process only
     * ever sees the order's new state.
     */
    synchronized boolean approveRelease(String paymentId) {
        return decidable(paymentId) && moved("release:" + paymentId, order(paymentId), "VALIDATED", "PENDING_REVIEW");
    }

    /** Payments takes no decision once the end of the hold has been reached. */
    private boolean decidable(String paymentId) {
        Instant ends = order(paymentId).holdEndsAt;
        return ends == null || clock.instant().isBefore(ends);
    }

    /** An approved decision inside payments refuses the order; false when it comes too late. */
    synchronized boolean approveRefusal(String paymentId) {
        if (!decidable(paymentId)) {
            return false;
        }
        V2 o = order(paymentId);
        if (!moved("refuse:" + paymentId, o, "BLOCKED", "PENDING_REVIEW")) {
            return false;
        }
        orderAmount.remove(paymentId);
        o.reasonCode = "PAYMENT_BLOCKED";
        o.reasonMessage = "INTERNAL_REASON";
        return true;
    }

    /** Payments' clock, which a test moves together with the process's. */
    volatile java.time.Clock clock = java.time.Clock.systemUTC();
    /** How long payments lets a hold wait, from its own bank profile; null is a payments that does not say. */
    volatile java.time.Duration holdFor = java.time.Duration.ofHours(24);
    /** How often each order was asked for, answered or not. */
    final Map<String, Integer> orderReads = new java.util.concurrent.ConcurrentHashMap<>();
    /** Payments cannot be reached for a read. */
    volatile boolean paymentsDown;
    /** The rate of an overseas order lapsed: payments ends the order FAILED at the submission and sends nothing. */
    volatile boolean rateExpired;
    /** When set, an approval given just before the end takes effect right before the process asks to end the order. */
    volatile boolean releasedBeforeExpiry;
    /** The internal reason each block carried. */
    final Map<String, String> internalReasons = new java.util.concurrent.ConcurrentHashMap<>();
    /** Payment types switched off, and the stop on the customer (a freeze of their own or an operator block). */
    final java.util.Set<String> suspendedTypes = java.util.concurrent.ConcurrentHashMap.newKeySet();
    volatile String partyStop;

    @Override
    public synchronized OrdersV2Gateway.Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId) {
        calls.add("blockOrder");
        V2 o = order(paymentId);
        move(key, o, "BLOCKED", "VALIDATED", "PENDING_REVIEW");
        orderAmount.remove(paymentId);
        internalReasons.put(paymentId, reasonCode);
        o.reasonCode = "PAYMENT_BLOCKED";
        o.reasonMessage = reasonCode;
        return view(paymentId, o);
    }

    /** Payments accepts this block only while the order is held and its end has been reached; a decision that came first keeps it. */
    @Override
    public synchronized Outcome endUndecided(String tenantId, String key, String paymentId, String reasonCode) {
        calls.add("endUndecided");
        if (releasedBeforeExpiry) {
            moved("release:" + paymentId, order(paymentId), "VALIDATED", "PENDING_REVIEW"); // approved in time, committed only now
        }
        V2 o = order(paymentId);
        if ("PENDING_REVIEW".equals(o.status) && (o.holdEndsAt == null || clock.instant().isBefore(o.holdEndsAt))) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "the hold has not ended"));
        }
        if (!moved(key, o, "BLOCKED", "PENDING_REVIEW")) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "not in review"));
        }
        orderAmount.remove(paymentId);
        internalReasons.put(paymentId, reasonCode);
        o.reasonCode = "PAYMENT_BLOCKED";
        o.reasonMessage = reasonCode;
        return new Done(view(paymentId, o));
    }

    /** The stops in the order payments applies them when an order is made. */
    @Override
    public Optional<String> find(String tenantId, String partyId, String paymentType) {
        return suspendedTypes.contains(paymentType) ? Optional.of("PAYMENT_TYPE_SUSPENDED") : Optional.ofNullable(partyStop);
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
    public synchronized Outcome requestAuthorisation(String tenantId, String key, String paymentId, String limitReservationId) {
        calls.add("requestAuthorisation");
        if (reservationLapsed) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "Limit reservation " + limitReservationId + " is EXPIRED"));
        }
        if (limitReservationId != null) {
            pinned.put(paymentId, limitReservationId);
        }
        order(paymentId).askedAhead = "SCHEDULED".equals(order(paymentId).status) || order(paymentId).askedAhead;
        if (!moved(key, order(paymentId), "PENDING_AUTH", "VALIDATED", "SCHEDULED")) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "not validated"));
        }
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
        o.status = o.askedAhead ? "SCHEDULED" : "VALIDATED"; // confirmed before its day, the order goes on waiting for it (D-122)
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
        if (!moved(key, o, "AUTHORISED", "VALIDATED")) {
            return new Refused(new Refusal("PAYMENT_STATE_CONFLICT", "not validated"));
        }
        return new Done(view(paymentId, o));
    }

    @Override
    public synchronized OrdersV2Gateway.Order submitToHub(String tenantId, String key, String paymentId) {
        calls.add("submitToHub");
        V2 o = order(paymentId);
        if (o.submittedAt != null && applied.contains(key)) {
            return view(paymentId, o); // the same call again
        }
        if (proxyRenewalRefused && "FAILED".equals(o.status) && applied.contains(key)) {
            return view(paymentId, o); // the same call again
        }
        if (!"AUTHORISED".equals(o.status)) {
            throw stateConflict(o.status + " cannot be submitted");
        }
        if (proxyRenewalRefused) {
            o.status = "FAILED";
            o.reasonCode = "PROXY_LOOKUP_EXPIRED";
            o.reasonMessage = "The name check timed out. Nothing was sent. Check the name again.";
            applied.add(key);
            if (lostSubmitAnswers-- > 0) {
                throw new DownstreamUnavailableException("payments did not answer in time", null);
            }
            return view(paymentId, o);
        }
        if (proxyRenewable == null && orders.containsKey(paymentId) && orders.get(paymentId).proxyLookupId() != null && proxyLookupExpiresAt.isBefore(Instant.now())) {
            throw stateConflict("the name check expired");
        }
        if (rateExpired) {
            o.status = "FAILED";
            o.reasonCode = "FX_QUOTE_EXPIRED";
            return view(paymentId, o);
        }
        hubSubmissions.merge(paymentId, 1, Integer::sum);
        if (hub == Hub.UNAVAILABLE) {
            throw new DownstreamUnavailableException("the payment hub is unavailable; nothing was sent", null);
        }
        o.submittedAt = Instant.now();
        applied.add(key);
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
            case PENDING_UNTIL_ACCEPTED -> {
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
        limitTypeOf.put(paymentId, limitType);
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
    /** What the customer was told, each message once. */
    public final java.util.List<AlertCommand> alerts = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** Per payment, the reservation its order keeps while it waits (#716). */
    public final Map<String, String> pinned = new java.util.concurrent.ConcurrentHashMap<>();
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

    /** When set, what payments answers to the check before sending; otherwise it compares {@link #limitPositions} as payments does. */
    volatile SendCheck sendCheck;
    /** How often payments does not answer that check before it does. */
    final java.util.concurrent.atomic.AtomicInteger sendCheckOutages = new java.util.concurrent.atomic.AtomicInteger();
    /** When set, the reservation ended: payments refuses the check before sending and, were it asked, to ask the customer. */
    volatile boolean reservationLapsed;
    /** The limit type each payment was counted under. */
    private final Map<String, String> limitTypeOf = new java.util.concurrent.ConcurrentHashMap<>();
    /** The payments the check was asked for, in order; not in {@code calls}. */
    final java.util.List<String> sendChecks = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public synchronized Optional<SendCheck> checkBeforeSending(String tenantId, String paymentId, String limitReservationId, String channel) {
        sendChecks.add(paymentId);
        if (sendCheckOutages.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new DownstreamUnavailableException("payments is down", null);
        }
        V2 o = order(paymentId);
        if (reservationLapsed) { // 409 PAYMENT_STATE_CONFLICT of the real payments, which the real client reads as empty
            return Optional.empty();
        }
        if (sendCheck != null) {
            return Optional.of(sendCheck);
        }
        Money amount = orderAmount.get(paymentId);
        var p = limitPositions.get(limitTypeOf.get(paymentId));
        Money counted = p != null && p.reserved().compareTo(amount) > 0 ? p.reserved() : amount;
        String code = p == null ? null : p.bankPerPayment() != null && amount.compareTo(p.bankPerPayment()) > 0 ? "PER_PAYMENT_LIMIT_EXCEEDED"
                : p.bankDaily() != null && counted.compareTo(p.bankDaily()) > 0 || p.customerDaily() != null && counted.compareTo(p.customerDaily()) > 0
                        ? "LIMIT_EXCEEDED" : null;
        return Optional.of(new SendCheck(code == null, code, counted, o.validUntil));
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
