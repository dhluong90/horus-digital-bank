package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** Something the customer is told, such as money received (#321) or a repeating payment that was not made. Plain words, no state names. */
public record PaymentAlert(String tenantId, String alertId, String partyId, Kind kind, String sourceKey, String paymentId, String accountId,
                           Money amount, String counterparty, String reasonCode, String entryReference, String title, String body, Instant createdAt,
                           Instant readAt) {

    /** {@code entryReference} is the reference of the account entry the alert is about, so the app opens that entry from the alert. */
    public enum Kind {
        CREDIT_RECEIVED, PAYMENT_RETURNED, RECALL_REQUESTED, REPAIR_RESOLVED, MANDATE_DEBIT, MANDATE_ENDED,
        /** A payment of a repeating plan was never made: there is no payment to open. */
        PLAN_PAYMENT_MISSED,
        /** A payment of a repeating plan was made on its day and did not go through. */
        PLAN_PAYMENT_FAILED,
        LIMIT_RAISED, MONEY_LOCK_RELEASED
    }
}
