package com.horus.bap.customer.application.port.out;

import java.time.Instant;
import java.util.Map;

/** iam {@code consumeStepUp}: spends the customer's one-time step-up for exactly the facts this service rebuilt from its own data (ADR-0010). */
public interface PayeeStepUp {

    sealed interface Outcome permits Consumed, Refused {
    }

    record Consumed(String authorisationRef, String authMethod, Instant verifiedAt) implements Outcome {
    }

    /** iam refused: wrong customer, action or facts, expired, or already used. The reason stays in iam's audit. */
    record Refused(String code) implements Outcome {
    }

    /** iam unreachable, slow, 5xx, or it refused this service's own token: nothing may change (fail closed). */
    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    Outcome consume(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String action, Map<String, String> binding);
}
