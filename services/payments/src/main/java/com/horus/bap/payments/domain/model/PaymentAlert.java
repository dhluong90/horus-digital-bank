package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** One line of the customer's alert list: money received (#321) or a payment that came back (#320). Plain words, no state names. */
public record PaymentAlert(String tenantId, String alertId, String partyId, Kind kind, String sourceKey, String paymentId, String accountId,
                           Money amount, String counterparty, String reasonCode, String title, String body, Instant createdAt,
                           Instant readAt) {

    public enum Kind { CREDIT_RECEIVED, PAYMENT_RETURNED }
}
