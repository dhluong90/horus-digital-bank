package com.horus.bap.paymentprocess.application.port.out;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Remembers which occurrence of a standing instruction already has a case (#312), so an event delivered twice starts one payment.
 * Payments also refuses a second order for the same occurrence; this marker stops the second case before it reaches payments.
 * <p>
 * A claim is a lease, not a lock for ever: a claim with no payment that is older than the lease belongs to a start that died, and the next
 * delivery (or the sweep) takes it over. Starting twice is safe because the payment id of an occurrence is fixed.
 */
public interface OccurrenceStarts {

    /** An occurrence taken and not yet started, for the sweep. */
    record Claim(String tenantId, String instructionId, String partyId, int occurrence) {
    }

    /** True when this call took the occurrence (new, or a stale claim with no payment); false when a case started or is being started. */
    boolean claim(String tenantId, String instructionId, String partyId, int occurrence, Duration lease);

    void started(String tenantId, String instructionId, int occurrence, String paymentId);

    /** Gives the occurrence back after a failed start, so the event can be tried again. */
    void release(String tenantId, String instructionId, int occurrence);

    /** Claims with no payment that are older than the lease: starts that died after claiming. */
    List<Claim> stale(Duration lease, int limit);

    /** How many occurrences of each tenant are taken and have no payment yet. */
    Map<String, Integer> unstarted();
}
