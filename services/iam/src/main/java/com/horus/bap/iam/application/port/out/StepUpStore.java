package com.horus.bap.iam.application.port.out;

import com.horus.bap.iam.domain.model.StepUpChallenge;
import java.time.Instant;
import java.util.Optional;

/** Persistence of step-up challenges. The lock methods hold a row lock until the surrounding transaction ends. */
public interface StepUpStore {

    void insert(StepUpChallenge challenge);

    Optional<StepUpChallenge> lock(String tenantId, String challengeId);

    Optional<StepUpChallenge> lockByTokenHash(String tenantId, String tokenHash);

    void update(StepUpChallenge challenge);

    int countIssuedSince(String tenantId, String partyId, Instant since);
}
