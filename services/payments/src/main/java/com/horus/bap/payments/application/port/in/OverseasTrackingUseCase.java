package com.horus.bap.payments.application.port.in;

import com.horus.bap.payments.domain.model.v2.TrackingStep;
import java.time.Instant;
import java.util.List;

/** The tracking of an overseas payment over days (M6, #336): record a step, read it as a customer may see it, and send the late to repair. */
public interface OverseasTrackingUseCase {

    /**
     * Records a step from the hub once. A repeat of the same hub message, or a step whose place on the ladder is not higher than the
     * one held, changes nothing. Never changes the order's status.
     *
     * @return true when the step was recorded
     */
    boolean onStep(String tenantId, String eventId, String paymentId, TrackingStep step, String correlationId);

    /**
     * What a customer sees.
     *
     * @param late     true past the resolution deadline of the payment's service level, or when the payment waits in repair: the app says
     *                 "we are looking into it" and never names repair
     */
    record Tracking(String paymentId, String status, List<Entry> steps, boolean late, Wording lateNotice) {
    }

    record Entry(String step, int sequence, String title, String line, String agentName, Instant trackedAt) {
    }

    record Wording(String title, String line) {
    }

    /** The steps of the party's own order; an order of another party or tenant, or one that is not overseas, is not found. */
    Tracking read(String tenantId, String partyId, String paymentId);

    /** Moves overseas payments past their resolution deadline to repair (UNKNOWN); returns how many moved. */
    int sweepOverdue(int batch);
}
