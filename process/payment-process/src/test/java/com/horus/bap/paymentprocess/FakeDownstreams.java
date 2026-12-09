package com.horus.bap.paymentprocess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Stands in for payments (with a simulated payment hub behind Payment Order v2), ledger, and customer services: in memory,
 * idempotent on the key, and records every call except the reads of the hub wait.
 */
class FakeDownstreams implements PaymentsGateway, LedgerGateway, AccountDirectory, CustomerGateway, OrdersV2Gateway {

    /** What the simulated hub does with a submitted order. */
    enum Hub { SETTLE, REJECT_AC04, LOST_STATUS, PENDING_THEN_ACCEPT, SILENT, UNAVAILABLE }

    /** A Payment PaymentsGateway.Order v2 as the fake payments service keeps it. */
    static final class V2 {
        String status = "INITIATED";
        boolean hubPending;
        Instant submittedAt;
        String reasonCode;
        String iso;
        int reads;
        Money total;
    }

    static final String EVERYDAY = "acc_01JD00000000000000000000A1";
    static final String SAVINGS = "acc_01JD00000000000000000000A2";

    final List<String> calls = new ArrayList<>();
    final Map<String, Object> byKey = new HashMap<>();
    final Map<String, Money> orderAmount = new HashMap<>();
    long everydayBalanceMinor = 500_000;
    boolean coreDown;
    boolean forcePartySuspended;
    Hub hub = Hub.SETTLE;
    boolean limitExceeded;
    final Map<String, V2> v2 = new HashMap<>();

    synchronized void reset() {
        calls.clear();
        byKey.clear();
        orderAmount.clear();
        everydayBalanceMinor = 500_000;
        coreDown = false;
        forcePartySuspended = false;
        hub = Hub.SETTLE;
        limitExceeded = false;
        v2.clear();
    }

    @Override
    public List<OwnedAccount> accountsOf(String tenantId, String customerId) {
        return List.of(new OwnedAccount(EVERYDAY, "SGD"), new OwnedAccount(SAVINGS, "SGD"));
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized PaymentsGateway.Order createOrder(String tenantId, String key, PaymentsGateway.NewOrder o) {
        if (byKey.containsKey(key)) {
            return (PaymentsGateway.Order) byKey.get(key);
        }
        calls.add("createOrder");
        Money total = o.amount();
        for (Money earlier : orderAmount.values()) {
            total = total.plus(earlier);
        }
        orderAmount.put(o.paymentId(), o.amount());
        PaymentsGateway.Order order = new PaymentsGateway.Order(o.paymentId(), "CREATED", total);
        byKey.put(key, order);
        return order;
    }

    @Override
    public synchronized HoldResult placeHold(String tenantId, String key, String paymentId, String accountId, Money amount) {
        if (byKey.containsKey(key)) {
            return (HoldResult) byKey.get(key);
        }
        calls.add("placeHold");
        HoldResult r = amount.minorUnits() > everydayBalanceMinor
                ? new HoldResult.Refused("INSUFFICIENT_FUNDS", "The available balance does not cover the amount.")
                : coreDown ? new HoldResult.Refused("CORE_UNAVAILABLE", "The bank core is not available.")
                : new HoldResult.Held("hld_" + paymentId);
        byKey.put(key, r);
        return r;
    }

    @Override
    public synchronized Optional<AccountFacts> accountFacts(String tenantId, String accountId) {
        calls.add("accountFacts");
        if ("acc_01JD00000000000000000000X1".equals(accountId)) {
            return Optional.of(new AccountFacts(accountId, "C-1004", "SGD", "FROZEN", "EVERYDAY", List.of("LEGAL_HOLD")));
        }
        if (SAVINGS.equals(accountId)) {
            return Optional.of(new AccountFacts(accountId, "C-1001", "SGD", "ACTIVE", "SAVINGS", List.of()));
        }
        return Optional.of(new AccountFacts(accountId, "C-1001", "SGD", "ACTIVE", "EVERYDAY", List.of()));
    }

    @Override
    public synchronized String capture(String tenantId, String key, String holdId, String creditAccountId) {
        if (byKey.containsKey(key)) {
            return (String) byKey.get(key);
        }
        calls.add("capture");
        everydayBalanceMinor -= 1;
        String jnl = "jnl_" + holdId;
        byKey.put(key, jnl);
        return jnl;
    }

    @Override
    public synchronized PostingResult captureWithScheme(String tenantId, String key, String holdId,
                                                          String creditAccountId, String scheme) {
        String journalId = capture(tenantId, key, holdId, creditAccountId);
        return new PostingResult("POSTED", journalId, "core_" + journalId, scheme);
    }

    @Override
    public synchronized Optional<PartyFacts> partyFacts(String tenantId, String partyId) {
        calls.add("partyFacts");
        String status = forcePartySuspended ? "SUSPENDED" : "ACTIVE";
        return Optional.of(new PartyFacts(partyId, "Satish Kumar", status, "CURRENT", "PRESTIGE", false, "PWA"));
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
    public synchronized PaymentsGateway.Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId) {
        calls.add("completeOrder");
        return new PaymentsGateway.Order(paymentId, "COMPLETED", null);
    }

    @Override
    public synchronized PaymentsGateway.Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        calls.add("rejectOrder");
        orderAmount.remove(paymentId);
        return new PaymentsGateway.Order(paymentId, "REJECTED", null);
    }

    @Override
    public synchronized ProxyConfirmResult confirmProxyLookup(String tenantId, String key, String lookupId, String paymentId) {
        calls.add("confirmProxyLookup");
        return new ProxyConfirmResult.Confirmed(new ProxyLookup(
                lookupId, "C-1001", "MOBILE", "+6591234567", "HORUSSGSG", SAVINGS, "S***", true, "CONFIRMED"));
    }

    @Override
    public synchronized Optional<FastParticipant> fastParticipant(String tenantId, String bankCode) {
        calls.add("fastParticipant");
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

    // ---- Payment Order v2 and the simulated hub --------------------------------------------------------------------

    private OrdersV2Gateway.Order view(String paymentId, V2 o) {
        return new OrdersV2Gateway.Order(paymentId, o.status, o.hubPending, o.submittedAt == null ? null : "ACKNOWLEDGED",
                o.submittedAt, o.reasonCode, null, o.iso, o.total);
    }

    private V2 order(String paymentId) {
        V2 o = v2.get(paymentId);
        if (o == null) {
            throw new IllegalStateException("no order " + paymentId);
        }
        return o;
    }

    @Override
    public synchronized OrdersV2Gateway.Order create(String tenantId, String key, OrdersV2Gateway.NewOrder o) {
        if (v2.containsKey(o.paymentId())) {
            return view(o.paymentId(), v2.get(o.paymentId()));
        }
        calls.add("createOrder");
        Money total = o.amount();
        for (Money earlier : orderAmount.values()) {
            total = total.plus(earlier);
        }
        orderAmount.put(o.paymentId(), o.amount());
        V2 created = new V2();
        created.total = total;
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
            case PENDING_THEN_ACCEPT -> {
                o.status = "ROUTED";
                o.hubPending = true;
            }
            case LOST_STATUS -> o.status = "SENT";
            default -> o.status = "ROUTED";
        }
        return view(paymentId, o);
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

    @Override
    public synchronized Reservation reserveLimit(String tenantId, String key, String partyId, String limitType, String paymentId,
                                                 Money amount, Money limit) {
        calls.add("reserveLimit");
        return limitExceeded ? new Exceeded("LIMIT_EXCEEDED", "Daily limit reached") : new Reserved("lim_" + paymentId.substring(4));
    }

    @Override
    public synchronized void releaseLimit(String tenantId, String key, String reservationKey) {
        calls.add("releaseLimit");
    }
}
