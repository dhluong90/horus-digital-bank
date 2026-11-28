package com.horus.bap.ledger;

import com.horus.bap.commons.money.Money;
import com.horus.bap.ledger.application.port.out.CorePort;
import java.util.HashMap;
import java.util.Map;

/** An in-memory core for the integration tests: balances, holds, idempotent postings, and a switch to make it unreachable. */
public class FakeCore implements CorePort {

    public boolean down;
    public int postingCalls;
    private final Map<String, Long> balance = new HashMap<>();
    private final Map<String, long[]> holds = new HashMap<>(); // id -> {amount}
    private final Map<String, String> holdAccount = new HashMap<>();
    private final Map<String, String> holdStatus = new HashMap<>();
    private final Map<String, String> postingsByKey = new HashMap<>();
    private final Map<String, String> holdsByKey = new HashMap<>();

    public void reset() {
        down = false;
        postingCalls = 0;
        balance.clear();
        holds.clear();
        holdAccount.clear();
        holdStatus.clear();
        postingsByKey.clear();
        holdsByKey.clear();
        balance.put("100-200001-1", 500000L);
        balance.put("100-200002-9", 1000000L);
        balance.put("100-300001-5", 30000L);
        balance.put("100-300002-3", 200000L);
        balance.put("100-300003-1", 150000L);
        balance.put("100-300004-9", 50000L);
        balance.put("100-400001-1", 500000L);
        for (String gl : new String[] {
                "GL-L-2350", "GL-L-2320", "GL-A-1230", "GL-L-2910", "GL-L-2930",
                "GL-R-4020", "GL-L-2410", "GL-A-1910", "GL-A-1110" }) {
            balance.put(gl, 0L);
        }
    }

    public long balanceOf(String id) {
        return balance.get(id);
    }

    private long held(String account) {
        return holdStatus.entrySet().stream().filter(e -> e.getValue().equals("ACTIVE") && holdAccount.get(e.getKey()).equals(account))
                .mapToLong(e -> holds.get(e.getKey())[0]).sum();
    }

    private void check() {
        if (down) {
            throw new CoreUnavailableException("down", null);
        }
    }

    @Override
    public CoreAccount getAccount(String id) {
        check();
        return new CoreAccount(id, Money.ofMinor("SGD", balance.get(id)), Money.ofMinor("SGD", balance.get(id) - held(id)));
    }

    @Override
    public CoreHold placeHold(String key, String account, Money amount, String reference) {
        check();
        if (holdsByKey.containsKey(key)) {
            return new CoreHold(holdsByKey.get(key), "ACTIVE");
        }
        if (balance.get(account) - held(account) < amount.minorUnits()) {
            throw new CoreRejectedException("CORE_INSUFFICIENT_FUNDS", "Insufficient funds");
        }
        String id = "HLD-" + (holds.size() + 1);
        holds.put(id, new long[] {amount.minorUnits()});
        holdAccount.put(id, account);
        holdStatus.put(id, "ACTIVE");
        holdsByKey.put(key, id);
        return new CoreHold(id, "ACTIVE");
    }

    @Override
    public CoreHold releaseHold(String key, String holdId) {
        check();
        holdStatus.put(holdId, "RELEASED");
        return new CoreHold(holdId, "RELEASED");
    }

    @Override
    public CorePosting postTransfer(String key, String debit, String credit, Money amount, String holdId, String reference) {
        check();
        postingCalls++;
        if (postingsByKey.containsKey(key)) {
            return new CorePosting(postingsByKey.get(key));
        }
        if (holdId != null) {
            holdStatus.put(holdId, "CONSUMED");
        }
        balance.merge(debit, -amount.minorUnits(), Long::sum);
        balance.merge(credit, amount.minorUnits(), Long::sum);
        String id = "PST-" + (postingsByKey.size() + 1);
        postingsByKey.put(key, id);
        return new CorePosting(id);
    }
}
