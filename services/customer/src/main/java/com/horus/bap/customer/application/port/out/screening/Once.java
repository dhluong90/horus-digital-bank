package com.horus.bap.customer.application.port.out.screening;

import java.util.function.Supplier;

/** Runs a write once per Idempotency-Key and tenant; a replay returns the stored result and writes nothing. */
public interface Once {

    <T> T run(String tenantId, String operation, String key, String requestText, Class<T> type, Supplier<T> effect);
}
