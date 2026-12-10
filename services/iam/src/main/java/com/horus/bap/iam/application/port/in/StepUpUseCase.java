package com.horus.bap.iam.application.port.in;

import com.horus.bap.iam.domain.model.StepUpBinding;
import com.horus.bap.iam.domain.model.StepUpDisplay;
import java.time.Instant;
import java.util.Map;

/** Customer step-up: start a challenge, verify it, and let the acting service use the result once. */
public interface StepUpUseCase {

    /** Who is calling: the tenant and customer from the token, the calling client, and the correlation id. */
    record Actor(String tenantId, String partyId, String client, String correlationId) {
    }

    record Challenge(String challengeId, String action, String method, String status, Instant expiresAt, int attemptsRemaining,
                     Map<String, String> methodData) {
    }

    record Verified(String challengeId, String status, String stepUpToken, String authMethod, Instant tokenExpiresAt) {
    }

    record Consumed(String authorisationRef, String authMethod, Instant verifiedAt) {
    }

    /** Refuses, in its own committed transaction, a customer locked out after too many locked challenges. */
    void admit(Actor actor);

    /**
     * Starts a challenge. Must run inside the caller's transaction (the idempotent write).
     *
     * @param method null for the first configured method
     */
    Challenge challenge(Actor actor, StepUpBinding binding, String method, StepUpDisplay display);

    /** Verifies the proof. A replay after success answers {@code STEP_UP_ALREADY_VERIFIED}; no token is minted without a proof. */
    Verified verify(Actor actor, String challengeId, String proof);

    Consumed consume(Actor actor, String stepUpToken, StepUpBinding binding, String idempotencyKey);

    /** Keyed hash for idempotency request text, so no fact value is stored in the idempotency table. */
    String requestFingerprint(String text);
}
