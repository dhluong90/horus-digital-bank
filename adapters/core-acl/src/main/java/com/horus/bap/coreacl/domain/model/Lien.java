package com.horus.bap.coreacl.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * A lien as the core holds it (Money Lock, capability 8). Unlike a hold it is not consumed by a debit: the core refuses
 * a debit that would take the balance below the active liens. {@code reference} is the caller's id (the Money Lock id).
 */
public record Lien(String lienId, String accountId, Money amount, String reference, String reason,
                   ReleaseRestriction releaseRestriction, String requestKey, LienStatus status, Instant placedAt,
                   Instant expiresAt, Instant releasedAt) {

    public Lien released(Instant at) {
        return new Lien(lienId, accountId, amount, reference, reason, releaseRestriction, requestKey, LienStatus.RELEASED,
                placedAt, expiresAt, at);
    }

    public Lien withStatus(LienStatus next) {
        return new Lien(lienId, accountId, amount, reference, reason, releaseRestriction, requestKey, next, placedAt,
                expiresAt, releasedAt);
    }

    /** True while the lien locks funds at {@code now}. */
    public boolean locksAt(Instant now) {
        return status == LienStatus.ACTIVE && (expiresAt == null || now.isBefore(expiresAt));
    }
}
