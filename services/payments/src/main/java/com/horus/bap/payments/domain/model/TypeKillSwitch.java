package com.horus.bap.payments.domain.model;

import java.time.Instant;

/** The kill switch of one payment type as approved and in force. */
public record TypeKillSwitch(String tenantId, String paymentType, boolean switchOff, String reason, String changeId,
                             String proposedBy, String approvedBy, Instant approvedAt) {

    /** The same switch, read under another name of its payment type. */
    public TypeKillSwitch named(String type) {
        return new TypeKillSwitch(tenantId, type, switchOff, reason, changeId, proposedBy, approvedBy, approvedAt);
    }
}
