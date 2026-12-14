package com.horus.bap.payments.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;

/**
 * A customer's own daily limit for one payment type (#300). {@code daily} is the limit in force. {@code pending} is a higher limit the
 * customer asked for with a step-up; it counts only once {@code pendingDue} (its wait has elapsed by the database clock), so a stolen
 * session that asks for more gains nothing during the wait. The customer's limit lowers the bank's caps and the rule set, never raises them.
 */
public record CustomerLimit(String tenantId, String partyId, String limitType, Money daily, Money pending, Instant pendingRequestedAt,
                            Instant pendingEffectiveAt, String pendingAuthRef, String pendingAuthMethod, boolean pendingDue, long version) {

    public static CustomerLimit lowered(String tenantId, String partyId, String limitType, Money daily) {
        return new CustomerLimit(tenantId, partyId, limitType, daily, null, null, null, null, null, false, 1);
    }

    /** What a payment is checked against today: the pending raise once its wait has elapsed, else the limit in force. */
    public Money effective() {
        return pending != null && pendingDue ? pending : daily;
    }

    /** A raise that has been asked for and whose wait is still running. */
    public boolean waiting() {
        return pending != null && !pendingDue;
    }

    public CustomerLimit withDaily(Money next) {
        return new CustomerLimit(tenantId, partyId, limitType, next, null, null, null, null, null, false, version);
    }

    public CustomerLimit withPending(Money next, Instant requestedAt, Instant effectiveAt, String authRef, String authMethod) {
        return new CustomerLimit(tenantId, partyId, limitType, daily, next, requestedAt, effectiveAt, authRef, authMethod, false, version);
    }

    /** The pending raise becomes the limit in force. */
    public CustomerLimit applied() {
        return withDaily(pending);
    }
}
