package com.horus.bap.payments.domain.model.v2;

import java.time.Instant;

/**
 * The order's single hand-off to the hub (D-082). {@code key} is the Idempotency-Key of the {@code :submit-to-hub} call
 * that made it, so a replay of that call is told apart from a second submission.
 */
public record SubmissionV2(State state, String key, String serviceLevel, String hubReference, HubStatus hubStatus, Long hubSequence,
                           Instant validUntil, Instant submittedAt, Instant statusAt) {

    public enum State { SUBMITTED, ACKNOWLEDGED, UNCONFIRMED }

    public static SubmissionV2 started(String key, String serviceLevel, Instant validUntil, Instant now) {
        return new SubmissionV2(State.SUBMITTED, key, serviceLevel, null, null, null, validUntil, now, null);
    }

    SubmissionV2 withState(State next) {
        return new SubmissionV2(next, key, serviceLevel, hubReference, hubStatus, hubSequence, validUntil, submittedAt, statusAt);
    }

    SubmissionV2 withStatus(HubStatus status, String reference, Long sequence, Instant at) {
        return new SubmissionV2(State.ACKNOWLEDGED, key, serviceLevel, reference != null ? reference : hubReference, status,
                sequence != null ? sequence : hubSequence, validUntil, submittedAt, at != null ? at : statusAt);
    }
}
