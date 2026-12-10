package com.horus.bap.iam.application.port.in;

import com.horus.bap.iam.domain.model.StepUpBinding;
import java.time.Instant;

/** Customer step-up: start a challenge, verify it, and let the acting service use the result once. */
public interface StepUpUseCase {

    /** Who is calling: the tenant and customer from the token, the calling client, and the correlation id. */
    record Actor(String tenantId, String partyId, String client, String correlationId) {
    }

    record Challenge(String challengeId, String action, String method, String status, Instant expiresAt, int attemptsRemaining) {
    }

    record Verified(String challengeId, String status, String stepUpToken, String authMethod, Instant tokenExpiresAt) {
    }

    record Consumed(String authorisationRef, String authMethod, Instant verifiedAt) {
    }

    /** @param method null for the first configured method */
    Challenge challenge(Actor actor, StepUpBinding binding, String method);

    Verified verify(Actor actor, String challengeId, String proof, String idempotencyKey);

    Consumed consume(Actor actor, String stepUpToken, StepUpBinding binding, String idempotencyKey);
}
