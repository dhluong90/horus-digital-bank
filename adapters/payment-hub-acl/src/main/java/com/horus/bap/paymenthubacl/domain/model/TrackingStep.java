package com.horus.bap.paymenthubacl.domain.model;

import java.time.Instant;

/**
 * One step of the hub's tracker for an overseas payment (#353): SENT, AT_INTERMEDIARY, CREDITED or any other step a hub
 * reports. {@code sequence} counts the steps of one order from 1; {@code trackedAt} is when the step happened on the hub's clock.
 */
public record TrackingStep(String step, String agentBic, String agentName, int sequence, Instant trackedAt) {
}
