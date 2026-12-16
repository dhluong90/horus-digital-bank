package com.horus.bap.customer.adapter.out.persistence.screening;

import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.customer.application.port.out.screening.Once;
import java.util.function.Supplier;

/** The idempotency of the shared executor (table cus_idempotency), seen from the application layer. */
public class IdempotentOnce implements Once {

    private final IdempotentExecutor executor;

    public IdempotentOnce(IdempotentExecutor executor) {
        this.executor = executor;
    }

    @Override
    public <T> T run(String tenantId, String operation, String key, String requestText, Class<T> type, Supplier<T> effect) {
        if (key == null || key.isBlank()) {
            throw new com.horus.bap.customer.application.service.screening.ScreeningRefused(400, "IDEMPOTENCY_KEY_REQUIRED",
                    "An Idempotency-Key is required.");
        }
        return executor.execute(tenantId, operation, key, requestText, 200, type, effect).body();
    }
}
