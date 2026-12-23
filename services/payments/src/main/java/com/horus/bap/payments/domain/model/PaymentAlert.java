package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** One line of the customer's alert list: money received (#321) or a payment that came back (#320). Plain words, no state names. */
public record PaymentAlert(String tenantId, String alertId, String partyId, Kind kind, String sourceKey, String paymentId, String accountId,
                           Money amount, String counterparty, String reasonCode, String entryReference, String title, String body, Instant createdAt,
                           Instant readAt) {

    /** {@code entryReference} is the reference of the account entry the alert is about, so the app opens that entry from the alert. */
    public enum Kind { CREDIT_RECEIVED, PAYMENT_RETURNED, RECALL_REQUESTED, REPAIR_RESOLVED, MANDATE_DEBIT, MANDATE_ENDED }
}
