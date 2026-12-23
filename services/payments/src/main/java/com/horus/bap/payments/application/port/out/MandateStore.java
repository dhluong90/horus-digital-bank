package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.MandateDebit;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What {@code payments} keeps about mandates, and only that: the last debits the hub advised (so the customer sees them and is
 * alerted), the inbox of hub events, the use of a step-up and the customer's cancel that the hub has not yet confirmed. The
 * mandate itself is never copied. Every read is by tenant and customer.
 */
public interface MandateStore {

    /** @return true the first time this hub event id is seen for the tenant; false for a duplicate */
    boolean firstSeen(String tenantId, String eventId, String eventType, String mandateId, Instant at);

    /** @return false when this debit id was already stored (a duplicate advice) */
    boolean insertDebit(MandateDebit debit);

    /** The last {@code limit} debits under each of the customer's mandates, newest first. */
    Map<String, List<MandateDebit>> recentDebits(String tenantId, String customerId, Set<String> mandateIds, int limit);

    /**
     * Spends the step-up reference for one subject, once. The same subject again is true (a repeat of the same call); any other
     * subject is false, so one proof can never approve two things.
     */
    boolean useStepUp(String tenantId, String authorisationRef, String subject, Instant at);

    /** The customer asked to cancel and the hub's answer is not known yet; the mandate shows as "cancelling" until it is. */
    void markCancelling(String tenantId, String customerId, String mandateId, Instant at);

    void clearCancelling(String tenantId, String customerId, String mandateId);

    Set<String> cancelling(String tenantId, String customerId);
}
