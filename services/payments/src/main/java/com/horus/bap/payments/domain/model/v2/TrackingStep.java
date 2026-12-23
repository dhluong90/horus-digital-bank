package com.horus.bap.payments.domain.model.v2;

import java.time.Instant;

/**
 * One step an overseas payment passed, as a customer may see it (D-137). {@code step} is the hub's allowlisted word or the neutral
 * {@code IN_PROGRESS}; {@code sequence} is the place on the customer ladder (1 to 4), not the hub's number. The agent is a bank,
 * never a person, and is absent on the neutral step.
 */
public record TrackingStep(String step, int sequence, String agentBic, String agentName, Instant trackedAt, String hubMessageId) {
}
