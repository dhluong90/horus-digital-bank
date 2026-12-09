package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;

/** The case steps of the {@code payment-order} process; the order steps are {@link OrderV2Steps}. */
public interface PaymentSteps {

    /**
     * Local step: stores the limit decision with the rule set version on the case. {@code dailyLimit} is what the rule set
     * states, {@code projectedDailyTotal} what the day's live orders add up to with this payment; either may be null.
     */
    void recordLimit(String tenantId, String paymentId, String decisionId, String outcome, Money dailyLimit, Money projectedDailyTotal);

    /** Local step: closes the case as COMPLETED or REJECTED. Closing a finished case again changes nothing. */
    void finish(String tenantId, String paymentId, String status, String reasonCode, String reasonMessage, String holdId, String journalId);
}
