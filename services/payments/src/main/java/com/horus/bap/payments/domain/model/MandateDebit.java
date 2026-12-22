package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * The hub's answer to one collection a biller made under a mandate ({@code payment-hub.debit.advised.v1}). It is kept only so the
 * customer can see the last debits under each mandate and be alerted; the money booking is the core's, and the hub decided.
 *
 * @param outcome    ACCEPTED or REFUSED
 * @param reasonCode NO_MANDATE, LIMIT_EXCEEDED, INSUFFICIENT_FUNDS, ACCOUNT_BLOCKED or UNMAPPED for a refusal, otherwise null
 * @param disputeClaim true when the collection was in flight as the customer cancelled: it stands, and the bank decides a dispute claim
 */
public record MandateDebit(String tenantId, String debitId, String mandateId, String customerId, Money amount, String outcome,
                           String reasonCode, boolean disputeClaim, Instant advisedAt) {
}
