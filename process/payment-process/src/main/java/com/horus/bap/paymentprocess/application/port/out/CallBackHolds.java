package com.horus.bap.paymentprocess.application.port.out;

import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold;
import java.util.Optional;

/** Read model of the hold of a payment, kept so the case read can show the customer's hold screen without a call to payments (#304). */
public interface CallBackHolds {

    void save(String tenantId, String paymentId, Hold hold);

    Optional<Hold> find(String tenantId, String paymentId);
}
