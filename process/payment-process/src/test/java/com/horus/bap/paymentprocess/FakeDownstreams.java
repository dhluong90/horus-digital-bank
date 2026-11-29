package com.horus.bap.paymentprocess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AccountDirectory;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Stands in for the payments and ledger services: in memory, idempotent on the key, and it records every call. */
class FakeDownstreams implements PaymentsGateway, LedgerGateway, AccountDirectory {

    static final String EVERYDAY = "acc_01JD00000000000000000000A1";
    static final String SAVINGS = "acc_01JD00000000000000000000A2";

    final List<String> calls = new ArrayList<>();
    final Map<String, Object> byKey = new HashMap<>();
    final Map<String, Money> orderAmount = new HashMap<>();
    long everydayBalanceMinor = 500_000;
    boolean coreDown;

    synchronized void reset() {
        calls.clear();
        byKey.clear();
        orderAmount.clear();
        everydayBalanceMinor = 500_000;
        coreDown = false;
    }

    @Override
    public List<OwnedAccount> accountsOf(String tenantId, String customerId) {
        return List.of(new OwnedAccount(EVERYDAY, "SGD"), new OwnedAccount(SAVINGS, "SGD"));
    }

    @Override
    @SuppressWarnings("unchecked")
    public synchronized Order createOrder(String tenantId, String key, NewOrder o) {
        if (byKey.containsKey(key)) {
            return (Order) byKey.get(key);
        }
        calls.add("createOrder");
        Money total = o.amount();
        for (Money earlier : orderAmount.values()) {
            total = total.plus(earlier);
        }
        orderAmount.put(o.paymentId(), o.amount());
        Order order = new Order(o.paymentId(), "CREATED", total);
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
        calls.add("capture");
        everydayBalanceMinor -= 1;
        return "jnl_" + holdId;
    }

    @Override
    public synchronized Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId) {
        calls.add("completeOrder");
        return new Order(paymentId, "COMPLETED", null);
    }

    @Override
    public synchronized Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage) {
        calls.add("rejectOrder");
        orderAmount.remove(paymentId);
        return new Order(paymentId, "REJECTED", null);
    }
}
