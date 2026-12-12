package com.horus.bap.payments.domain.model;

import java.time.Instant;

/**
 * One append-only audit row of a Money Lock. {@code actor} is the customer for a customer action, {@code SYSTEM} for the release
 * job and {@code CORE} for a release the core made on its own. {@code authorisationRef} and {@code authMethod} are the iam proof of
 * a step-up; the row {@code RELEASE_AUTHORISED} is written before the core is asked to release and names the proof relied on.
 */
public record MoneyLockAudit(String tenantId, String lockId, Action action, String actor, String authorisationRef, String authMethod,
                             String detail, Instant at) {

    public enum Action {
        LOCKED, LOCK_REFUSED, UNLOCK_REQUESTED, UNLOCK_CANCELLED, RELEASE_AUTHORISED, RELEASE_REFUSED_NO_PROOF, RELEASED,
        RELEASED_BY_CORE, PLACING_ADOPTED, PLACING_ABANDONED
    }

    public static final String SYSTEM = "SYSTEM";
    public static final String CORE = "CORE";
}
