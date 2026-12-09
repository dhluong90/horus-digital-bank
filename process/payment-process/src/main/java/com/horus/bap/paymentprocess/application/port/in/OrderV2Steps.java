package com.horus.bap.paymentprocess.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.NewOrder;
import com.horus.bap.paymentprocess.application.port.out.OrdersV2Gateway.Order;
import java.util.Map;

/**
 * The steps of {@code payment-order} and {@code pay-hub-submit-v1} that act on the Payment Order v2 (#274). Remote steps
 * carry the step's idempotency key; refusals come back as data for the process to route on.
 */
public interface OrderV2Steps {

    /** Creates the order with the debtor's KYC name from the customer service. */
    Order create(String tenantId, String key, NewOrder order);

    Order validate(String tenantId, String key, String paymentId);

    Order reject(String tenantId, String key, String paymentId, String reasonCode, String reasonMessage);

    /** @return outcome RESERVED with reservationId, or EXCEEDED with reasonCode and reasonMessage */
    Map<String, Object> reserveLimit(String tenantId, String key, String partyId, String paymentType, String paymentId, Money amount,
                                     Money dailyLimit);

    void releaseLimit(String tenantId, String key, String paymentId);

    /** @return outcome AUTHORISED, or REFUSED with reasonCode and reasonMessage */
    Map<String, Object> authorise(String tenantId, String key, String paymentId, String limitReservationId);

    /** The single hub submission. */
    Order submitToHub(String tenantId, String key, String paymentId);

    /**
     * One tick of the hub wait: reads the order and decides. Queries the hub once the status timeout has passed and the hub
     * does not report the order pending, marks it UNKNOWN when the queries are used up, and sends a pending order to repair
     * after the pending deadline.
     *
     * @param queries status queries made so far
     * @return action WAIT, SETTLED, FAILED or REPAIR, with queries, reasonCode and status
     */
    Map<String, Object> hubCheck(String tenantId, String paymentId, int queries);
}
