package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/** A request to lock {@code amount} on {@code accountId} until released under {@code releaseRestriction}. */
public record PlaceLien(String accountId, Money amount, String reference, String reason, ReleaseRestriction releaseRestriction,
                        Instant expiresAt) {
}
