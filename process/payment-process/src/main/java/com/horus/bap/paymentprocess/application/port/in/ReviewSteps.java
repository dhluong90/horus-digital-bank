package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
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

    /** Reads the order. A held order whose end payments gave has passed is {@link Next#EXPIRE}; with no end given, only a decision ends it. */
    Next look(String tenantId, String paymentId);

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

    /**
     * The payment as the last check before it is sent sees it (#716).
     *
     * @param limitReservationId what it holds of the customer's limit
     * @param limitChannel       the channel whose limits apply, or null
     * @param asking             whether the customer is asked to confirm next, so there must be time left for that
     */
    record Outgoing(String paymentId, String partyId, String paymentType, String proxyLookupId, String limitReservationId,
                    String limitChannel, boolean asking) {
    }

    /**
     * @param reasonCode   what stops the payment now, or null
     * @param countedToday what was counted on its day up to and including this payment; null when something else stopped it first
     * @param repair       whether an operator must look at it: the payment no longer holds its part of the limit, so it cannot be sent
     */
    record LastCheck(String reasonCode, Money countedToday, boolean repair) {

        public LastCheck(String reasonCode, Money countedToday) {
            this(reasonCode, countedToday, false);
        }
    }

    /**
     * What stops the payment now: a stop of the bank, a name check or a rate that ended, or a limit payments holds that was lowered since the
     * payment was counted. Nothing is assumed: an answer that cannot be had fails the step, which is then tried again.
     *
     * @throws com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException when payments cannot tell
     */
    LastCheck lastCheck(String tenantId, Outgoing payment);
}
