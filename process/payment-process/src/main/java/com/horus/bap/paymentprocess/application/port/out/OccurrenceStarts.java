package com.horus.bap.paymentprocess.application.port.out;

/**
 * Remembers which occurrence of a standing instruction already has a case (#312), so an event delivered twice starts one payment.
 * Payments also refuses a second order for the same occurrence; this marker stops the second case before it reaches payments.
 */
public interface OccurrenceStarts {

    /** True when this call took the occurrence; false when a case already started or is being started. */
    boolean claim(String tenantId, String instructionId, int occurrence);

    void started(String tenantId, String instructionId, int occurrence, String paymentId);

    /** Gives the occurrence back after a failed start, so the event can be tried again. */
    void release(String tenantId, String instructionId, int occurrence);
}
