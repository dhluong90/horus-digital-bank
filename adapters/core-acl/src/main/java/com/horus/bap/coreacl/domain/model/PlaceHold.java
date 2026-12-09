package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** A request to earmark {@code amount} on {@code accountId} for the payment {@code reference}. */
public record PlaceHold(String accountId, Money amount, String reference, String purpose, Instant expiresAt) {
}
