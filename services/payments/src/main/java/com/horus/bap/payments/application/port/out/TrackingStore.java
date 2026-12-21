package com.horus.bap.payments.application.port.out;

import com.horus.bap.payments.domain.model.v2.TrackingStep;
import java.util.List;

/** The customer-visible tracking steps of overseas payments (M6, #336). Every query carries the tenant. */
public interface TrackingStore {

    /**
     * Records the step unless the order already holds one with the same or a higher sequence (the ladder only moves forward);
     * true when it was recorded. Call inside the transaction that holds the order's row lock.
     */
    boolean record(String tenantId, String paymentId, TrackingStep step);

    /** The steps of the order, lowest sequence first. */
    List<TrackingStep> steps(String tenantId, String paymentId);
}
