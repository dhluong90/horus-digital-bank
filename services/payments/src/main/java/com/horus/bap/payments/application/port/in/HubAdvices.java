package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** The hub events that are not an order status: a credit advice (#321) and a recall answer (#319). */
public interface HubAdvices {

    record Credit(String tenantId, String eventId, String accountId, Money amount, String hubReference, String hubMessageId,
                  String counterpartyNameMasked, Instant bookedAt, String correlationId) {
    }

    /** True when an alert was raised; false for a repeat, an unknown account or an account with no customer. */
    boolean onCredit(Credit c);

    boolean onRecallAnswer(String tenantId, String eventId, String paymentId, String hubRecallId, boolean accepted, String reasonCode,
                           Instant answeredAt, String correlationId);
}
