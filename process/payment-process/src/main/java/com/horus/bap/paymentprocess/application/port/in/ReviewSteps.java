package com.horus.bap.paymentprocess.application.port.in;

import java.time.Instant;
import java.util.Optional;

/**
 * The steps of {@code payment-order} that finish an order held for a check (#674). The state payments holds decides, never who changed it
 * or whether an event came: the process looks again on every beat.
 */
public interface ReviewSteps {

    /** What the process does next with a held order. */
    enum Next {
        /** No decision yet, or payments cannot say: look again on the next beat. */
        WAIT,
        /** No decision, and the time a hold may wait has passed: end it as refused. */
        EXPIRE,
        /** The order was let go: the checks that still apply run again before it is sent. */
        RELEASED,
        /** The order was refused. */
        REFUSED,
        /** The order is in a state no decision leads to: a person looks at the case. */
        REPAIR
    }

    /** @param endsAt when payments ends the wait for a decision; null when payments did not say, and then only a decision ends it */
    Next look(String tenantId, String paymentId, Instant endsAt);

    /**
     * Ends an order nobody decided on. A decision that came first wins: the answer is then {@link Next#WAIT}, and the next look finds the
     * state that decision left.
     */
    Next expire(String tenantId, String key, String paymentId);

    /**
     * The stop that applies to this payment now, read again because it may have been placed while the order was held.
     *
     * @param proxyLookupId the name check the payment was made with, or null
     * @return the refusal code, or empty when nothing stops the payment
     */
    Optional<String> stop(String tenantId, String partyId, String paymentType, String proxyLookupId);
}
