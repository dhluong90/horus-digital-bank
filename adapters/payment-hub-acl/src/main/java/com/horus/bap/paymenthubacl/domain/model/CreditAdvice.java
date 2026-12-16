package com.horus.bap.paymenthubacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * An inbound credit the bank's hub booked into one of our accounts (camt.054). No payment order exists for it; the ACL relays it
 * as {@code payment-hub.credit.received.v1} keyed {@code tenantId:accountId}. {@code hubMessageId} is the inbox key.
 */
public record CreditAdvice(String hubMessageId, String accountId, Money amount, String endToEndId, String uetr, String hubReference,
                           String counterpartyNameMasked, String serviceLevel, Instant bookedAt) {
}
