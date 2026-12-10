package com.horus.bap.iam.domain.model;

import java.time.Instant;

/**
 * One step-up challenge for one customer and one action. Secrets are kept as hashes only: the binding, the token and
 * whatever the proof verifier keeps in {@code verifierState}.
 */
public record StepUpChallenge(String tenantId, String challengeId, String partyId, String action, String method,
                              String bindingHash, String verifierState, StepUpStatus status, int attempts, int maxAttempts,
                              Instant createdAt, Instant expiresAt, Instant verifiedAt, String tokenHash,
                              Instant tokenExpiresAt, String consumeKey, Instant consumedAt) {

    public static StepUpChallenge issue(String tenantId, String challengeId, String partyId, String action, String method,
                                        String bindingHash, String verifierState, int maxAttempts, Instant now, Instant expiresAt) {
        return new StepUpChallenge(tenantId, challengeId, partyId, action, method, bindingHash, verifierState,
                StepUpStatus.PENDING, 0, maxAttempts, now, expiresAt, null, null, null, null, null);
    }

    public int attemptsRemaining() {
        return Math.max(0, maxAttempts - attempts);
    }

    public boolean expiredAt(Instant now) {
        return !now.isBefore(expiresAt);
    }

    public boolean tokenValidAt(Instant now) {
        return tokenExpiresAt != null && now.isBefore(tokenExpiresAt);
    }

    /** A wrong proof: one attempt used; the last allowed attempt locks the challenge. */
    public StepUpChallenge failedAttempt() {
        int used = attempts + 1;
        return with(used >= maxAttempts ? StepUpStatus.LOCKED : StepUpStatus.PENDING, used, verifiedAt, tokenHash, tokenExpiresAt,
                consumeKey, consumedAt);
    }

    public StepUpChallenge verified(String newTokenHash, Instant now, Instant tokenExpiry) {
        return with(StepUpStatus.VERIFIED, attempts, now, newTokenHash, tokenExpiry, consumeKey, consumedAt);
    }

    public StepUpChallenge expired() {
        return with(StepUpStatus.EXPIRED, attempts, verifiedAt, tokenHash, tokenExpiresAt, consumeKey, consumedAt);
    }

    public StepUpChallenge consumed(String key, Instant now) {
        return with(StepUpStatus.CONSUMED, attempts, verifiedAt, tokenHash, tokenExpiresAt, key, now);
    }

    /** A token used wrongly is burned, so a second guess with it fails too. */
    public StepUpChallenge revoked() {
        return with(StepUpStatus.REVOKED, attempts, verifiedAt, tokenHash, tokenExpiresAt, consumeKey, consumedAt);
    }

    private StepUpChallenge with(StepUpStatus s, int a, Instant vAt, String tHash, Instant tExp, String cKey, Instant cAt) {
        return new StepUpChallenge(tenantId, challengeId, partyId, action, method, bindingHash, verifierState, s, a, maxAttempts,
                createdAt, expiresAt, vAt, tHash, tExp, cKey, cAt);
    }
}
