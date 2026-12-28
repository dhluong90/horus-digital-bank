package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import com.horus.bap.paymentprocess.domain.model.LimitPosition;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

/**
 * The steps of {@code payment-order} and {@code pay-hub-submit-v1} that act on the Payment Order v2 (#274). Remote steps
 * carry the step's idempotency key; refusals come back as data for the process to route on.
 */
public interface OrderV2Steps {

    /** Creates the order with the debtor's KYC name from the customer service. */
    Order create(String tenantId, String key, NewOrder order);

    /** Reads the order as payments holds it now: the process reads it again on the day a scheduled payment runs (#311). */
    Order read(String tenantId, String paymentId);

    /** Reads the order when its case goes on after waiting. The amount of the order counts; the case takes it over (#740). */
    Order readAgain(String tenantId, String paymentId);

    Order validate(String tenantId, String key, String paymentId);

    Order reject(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    /**
     * Rejects an order that may have ended meanwhile, for example because the customer cancelled it (#740). An order that already ended stays
     * as it is.
     *
     * @return false when the order had already ended
     */
    boolean rejectUnlessEnded(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    /**
     * Holds the order for a check (#305). {@code waitsForDecision}: the instance that asks waits and sends the payment on when it is let go
     * (#676); without it payments lets the payment only be refused.
     */
    Order holdForReview(String tenantId, String key, String paymentId, String reviewCaseId, boolean waitsForDecision);

    /** Blocks the order after a true screening hit (#305). */
    Order block(String tenantId, String key, String paymentId, String reasonCode, String reviewCaseId);

    /**
     * Refuses a payment above the per-payment limit of its pay-limits row before anything is sent to payments, else reserves the daily limit.
     *
     * @param perPaymentLimit the perTxnLimit the rule set gave, or null when its row sets none (then no per-payment check is made)
     * @return outcome RESERVED with reservationId, or EXCEEDED with reasonCode and reasonMessage
     */
    Map<String, Object> reserveLimit(String tenantId, String key, String partyId, String paymentType, String paymentId, Money amount,
                                     Money dailyLimit, Money perPaymentLimit, String channel);

    /** The limits behind a refusal and the day's reserved total, as payments holds them; empty when they cannot be read. */
    Optional<LimitPosition> limitPosition(String tenantId, String partyId, String limitType, String currency, String channel);

    void releaseLimit(String tenantId, String key, String paymentId);

    /** @return outcome AUTHORISED, or REFUSED with reasonCode and reasonMessage */
    Map<String, Object> authorise(String tenantId, String key, String paymentId, String limitReservationId);

    /** The single hub submission. */
    Order submitToHub(String tenantId, String key, String paymentId);

    /** The wait variable at the start of the hub wait: no read yet, waiting since now. */
    Map<String, Object> hubWaitStart();

    /**
     * Whether a beat of the engine timer should read the order: the tenant's tick has passed since the last read, or its
     * pending tick while the hub reports the order pending. Reads nothing.
     *
     * @param readAt  when the order was last read, or null before the first read
     * @param pending whether the last read found the order pending at the hub
     */
    boolean hubTickDue(String tenantId, Instant readAt, boolean pending);

    /**
     * One tick of the hub wait: reads the order and decides. Queries the hub once the status timeout has passed and the hub
     * does not report the order pending, marks it UNKNOWN when the queries are used up, sends a pending order to repair
     * after the pending deadline, and sends an order that was never submitted to repair after the status timeout.
     *
     * @param queries      status queries made so far
     * @param waitingSince when the wait started
     * @return action WAIT, SETTLED, FAILED or REPAIR, with queries, reasonCode, status, pending, readAt and waitingSince
     */
    Map<String, Object> hubCheck(String tenantId, String paymentId, int queries, Instant waitingSince);
}
