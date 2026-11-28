package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.LedgerGateway.HoldResult;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.PaymentsGateway.Order;

/** What each step of the {@code payment-order} process does. Remote steps carry the step's idempotency key. */
public interface PaymentSteps {

    Order createOrder(String tenantId, String key, NewOrder order);

    HoldResult placeHold(String tenantId, String key, String paymentId, String accountId, Money amount);

    /** @return the journal id */
    String capture(String tenantId, String key, String holdId, String creditAccountId);

    Order completeOrder(String tenantId, String key, String paymentId, String holdId, String journalId);

    Order rejectOrder(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    /**
     * Local step: stores the limit decision with the rule set version on the case. {@code dailyLimit} is what the rule set
     * states, {@code projectedDailyTotal} what the day's live orders add up to with this payment; either may be null.
     */
    void recordLimit(String tenantId, String paymentId, String decisionId, String outcome, Money dailyLimit, Money projectedDailyTotal);

    /** Local step: closes the case as COMPLETED or REJECTED. Closing a finished case again changes nothing. */
    void finish(String tenantId, String paymentId, String status, String reasonCode, String reasonMessage, String holdId, String journalId);
}
