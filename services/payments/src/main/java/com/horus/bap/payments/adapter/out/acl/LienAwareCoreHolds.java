package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreHolds;
import com.horus.bap.payments.application.port.out.CoreLiens;
import java.time.Instant;

/**
 * Tells "not enough money" from "the money is locked". The core refuses a hold on the available balance and answers
 * {@code CORE_INSUFFICIENT_FUNDS} either way. When the refusal came and the account's balance would cover the amount, but the balance
 * less the active liens (Money Lock) would not, the order is refused with {@code FUNDS_LOCKED} so the customer is told to unlock money
 * and not to add funds. If the core cannot be read for this, the plain {@code INSUFFICIENT_FUNDS} stands: it is the safe answer.
 */
public class LienAwareCoreHolds implements CoreHolds {

    /** The reason code of an order refused because liens hold the money; part of the payments contract. */
    public static final String FUNDS_LOCKED = "FUNDS_LOCKED";

    private final CoreHolds holds;
    private final CoreAccounts accounts;
    private final CoreLiens liens;

    public LienAwareCoreHolds(CoreHolds holds, CoreAccounts accounts, CoreLiens liens) {
        this.holds = holds;
        this.accounts = accounts;
        this.liens = liens;
    }

    @Override
    public PlaceOutcome place(String tenantId, String paymentId, String accountId, Money amount, Instant expiresAt) {
        PlaceOutcome outcome = holds.place(tenantId, paymentId, accountId, amount, expiresAt);
        if (!(outcome instanceof Insufficient)) {
            return outcome;
        }
        if (LockedFunds.onlyTheLockedMoneyIsShort(accounts, liens, tenantId, accountId, amount)) {
            return new Insufficient(FUNDS_LOCKED, "The balance covers the amount, but active liens hold the money.");
        }
        return outcome;
    }

    @Override
    public void release(String tenantId, String holdId, String paymentId) {
        holds.release(tenantId, holdId, paymentId);
    }
}
