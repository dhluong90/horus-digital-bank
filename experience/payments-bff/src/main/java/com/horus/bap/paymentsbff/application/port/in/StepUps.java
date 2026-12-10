package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Verified;
import java.util.Map;

/** Customer step-up for payments, payees and PayNow links. The server decides when it is needed; the app only shows it. */
public interface StepUps {

    /**
     * Starts a step-up. For the order-sign action the binding and the display are derived from the stored order and the
     * client sends only {@code paymentId}; for other actions the client binding is forwarded and the payee is masked.
     */
    Issued challenge(String tenantId, String customerId, String idempotencyKey, String action, String method, Map<String, String> binding);

    Verified verify(String tenantId, String customerId, String idempotencyKey, String challengeId, String proof);
}
