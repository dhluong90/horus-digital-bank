package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * One append-only audit row of a customer limit. {@code actor} is the customer for their own action and {@code SYSTEM} for the apply
 * job. {@code authorisationRef} and {@code authMethod} are the iam proof of a raise.
 */
public record CustomerLimitAudit(String tenantId, String partyId, String limitType, Action action, String actor, Money previous,
                                 Money next, Instant effectiveAt, String authorisationRef, String authMethod, Instant at) {

    public enum Action {
        LOWERED, RAISE_REQUESTED, RAISE_APPLIED, RAISE_CANCELLED
    }

    public static final String SYSTEM = "SYSTEM";
}
