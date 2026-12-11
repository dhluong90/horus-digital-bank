package com.horus.bap.payments.application.port.out;

import java.time.Instant;
import java.util.Map;

/**
 * The customer's verified step-up in {@code iam} (ADR-0010, {@code consumeStepUp}). payments spends the token once, just before
 * it acts, with the binding rebuilt from its own stored order and its own service token; the caller never supplies the
 * authorisation reference. A refusal is data; an iam that cannot be reached, answers 5xx or refuses the service token is
 * {@link Unavailable}, and the caller must then act as if the step-up failed (fail closed).
 */
public interface CustomerStepUp {

    /**
     * @param tenantId       the tenant of the order
     * @param customerId     the party who owns the order; sent in the on-behalf header, never taken from a request body
     * @param idempotencyKey key of this use at iam; the same key and binding answer the first result
     * @param stepUpToken    the one-time token the customer received from verify
     * @param action         the step-up action, for example PAYMENT_ORDER_SIGN
     * @param binding        the facts the customer approved, rebuilt by payments
     */
    Outcome consume(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String action,
                    Map<String, String> binding);

    sealed interface Outcome permits Consumed, Refused {
    }

    /** Used once. {@code authorisationRef} is the challenge id; payments accepts it for one order only. */
    record Consumed(String authorisationRef, String authMethod, Instant verifiedAt) implements Outcome {
    }

    /** iam refused the token: unknown, used, expired, of another customer, action or binding. iam alone knows which. */
    record Refused(String code) implements Outcome {
    }

    /** iam did not give an answer that can be trusted; nothing may be signed. */
    final class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
