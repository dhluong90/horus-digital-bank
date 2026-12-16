package com.horus.bap.iam.application.port.out;

import com.horus.bap.iam.domain.model.StepUpChallenge;
import java.time.Instant;
import java.util.Optional;

/** Persistence of step-up challenges. The lock methods hold a row lock until the surrounding transaction ends. */
public interface StepUpStore {

    void insert(StepUpChallenge challenge);

    /** Serialises step-up starts of one customer until the transaction ends (transaction-scoped advisory lock). */
    void lockParty(String tenantId, String partyId);

    /** Reads without a lock, for checks done before any network call. */
    Optional<StepUpChallenge> find(String tenantId, String challengeId);

    int countLockedSince(String tenantId, String partyId, Instant since);

    Optional<StepUpChallenge> lock(String tenantId, String challengeId);

    Optional<StepUpChallenge> lockByTokenHash(String tenantId, String tokenHash);

    void update(StepUpChallenge challenge);

    /** Expires every PENDING challenge of the customer; returns how many. Call under {@link #lockParty}. */
    int expirePending(String tenantId, String partyId);

    int countIssuedSince(String tenantId, String partyId, Instant since);
}
