package com.horus.bap.paymentsbff.application.port.out;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.domain.model.CustomerLimit;
import java.util.List;

/** The payments service: the customer's own limits. Called with this service's token and the customer named in a verified header. */
public interface CustomerLimitsGateway {

    /** {@code replayed} is true when payments answered the first result of the same key again. */
    record Changed(CustomerLimit limit, boolean replayed) {
    }

    List<CustomerLimit> list(String tenantId, String customerId);

    /** {@code stepUpToken} is null unless the customer is raising the limit; payments decides and answers {@code STEP_UP_REQUIRED}. */
    Changed set(String tenantId, String customerId, String idempotencyKey, String limitType, Money limit, String stepUpToken);

    Changed cancelRaise(String tenantId, String customerId, String idempotencyKey, String limitType);
}
