package com.horus.bap.payments.domain.model;

import java.time.Instant;
import java.util.List;

/** Effective payment control status for a party and optional payment type (W19). */
public record ControlEvaluation(
    String partyId,
    boolean killSwitch,
    String killSwitchReason,
    Instant killSwitchActivatedAt,
    boolean blocked,
    boolean allowed,
    String reasonCode,
    String reasonMessage,
    List<PaymentBlock> activeBlocks,
    long version,
    Instant updatedAt
) {
}
