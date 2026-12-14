package com.horus.bap.paymentsbff.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway.Changed;
import com.horus.bap.paymentsbff.domain.model.CustomerLimit;
import java.util.List;

/** The signed-in customer sees and lowers their own daily limits, and raises them with a step-up and a wait that payments owns. */
public interface CustomerLimitsUseCase {

    List<CustomerLimit> list(String tenantId, String customerId);

    /** Lowering needs no token. With a token, it counts against the step-up limit of the customer, like a payment's. */
    Changed set(String tenantId, String customerId, String idempotencyKey, String limitType, Money limit, String stepUpToken);

    /** No step-up: keeping the lower limit is always allowed. */
    Changed cancelRaise(String tenantId, String customerId, String idempotencyKey, String limitType);
}
