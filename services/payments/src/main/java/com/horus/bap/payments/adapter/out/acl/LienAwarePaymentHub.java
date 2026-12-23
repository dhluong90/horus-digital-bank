package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.horus.bap.payments.application.port.out.PaymentHub;

/**
 * Tells the customer "the money is locked" when the hub refuses a payment for funds. The hub checks the available balance, which is
 * net of Money Lock, and refuses with {@code INSUFFICIENT_FUNDS} either way. When the balance would cover the amount but the balance
 * less the active liens would not, the order is refused with {@code FUNDS_LOCKED} so the customer is told to unlock money and not to
 * add funds. Nothing more is sent or changed: only the reason of a refusal that already happened. Called outside any transaction.
 */
public class LienAwarePaymentHub implements PaymentHub {

    /** The reason code of an order refused because liens hold the money; part of the payments contract. */
    public static final String FUNDS_LOCKED = LienAwareCoreHolds.FUNDS_LOCKED;
    private static final String INSUFFICIENT_FUNDS = "INSUFFICIENT_FUNDS";

    private final PaymentHub hub;
    private final CoreAccounts accounts;
    private final CoreLiens liens;

    public LienAwarePaymentHub(PaymentHub hub, CoreAccounts accounts, CoreLiens liens) {
        this.hub = hub;
        this.accounts = accounts;
        this.liens = liens;
    }

    @Override
    public ProxyAnswer lookupProxy(String tenantId, String proxyType, String proxyValue) {
        return hub.lookupProxy(tenantId, proxyType, proxyValue);
    }

    @Override
    public SubmitOutcome submit(String tenantId, Instruction instruction) {
        SubmitOutcome outcome = hub.submit(tenantId, instruction);
        if (outcome instanceof Refused r && INSUFFICIENT_FUNDS.equals(r.reasonCode()) && instruction.debtorAccountId() != null
                && LockedFunds.onlyTheLockedMoneyIsShort(accounts, liens, tenantId, instruction.debtorAccountId(), instruction.amount())) {
            return new Refused(FUNDS_LOCKED, "The balance covers the amount, but active liens hold the money.", r.isoReasonCode(),
                    r.hubReference());
        }
        return outcome;
    }

    @Override
    public QuoteOutcome requestFxQuote(String tenantId, QuoteRequest request) {
        return hub.requestFxQuote(tenantId, request);
    }

    @Override
    public StatusAnswer status(String tenantId, String endToEndId) {
        return hub.status(tenantId, endToEndId);
    }
}
