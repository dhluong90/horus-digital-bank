package com.horus.bap.payments.application.port.in;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.domain.model.CustomerLimit;
import java.util.List;

/** The customer's own lower limits (#300). The customer is the one the caller acts for, never taken from a body. */
public interface CustomerLimitUseCase {

    /**
     * One payment type as the customer sees it.
     *
     * @param bankMaximum the most the customer can set: the strictest of the bank's caps for the type, or null when the bank has none here
     * @param limit       the customer's limit in force, or null when they have not set one
     * @param used        what is reserved or spent today under this type
     * @param waiting     the limit row when a raise is waiting, else null
     */
    record View(String limitType, String currency, Money bankMaximum, Money limit, Money used, CustomerLimit waiting) {
    }

    List<View> list(String tenantId, String customerId);

    /**
     * Sets the daily limit of one type. At or below the limit in force it applies at once; above it, it needs {@code stepUpToken} (spent
     * here, once, never stored) and waits. Above the bank's maximum it is refused.
     */
    CustomerLimit set(String tenantId, String customerId, String key, String limitType, Money requested, String stepUpToken,
                      String correlationId);

    /** Drops a raise that is still waiting; the lower limit stays. No step-up needed. */
    CustomerLimit cancelRaise(String tenantId, String customerId, String limitType, String correlationId);

    /** Makes every raise whose wait has elapsed the limit in force, in its own tenant. @return how many were applied */
    int applyDue(int batch);
}
