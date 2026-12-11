package com.horus.bap.paymentprocess.application.port.out;

import java.time.Instant;
import java.util.Optional;

/**
 * Holds a customer's step-up token between the route that received it and the process step that hands it to payments, so the
 * process engine only ever sees an opaque reference. A row is removed as soon as payments has answered, and by its expiry.
 */
public interface StepUpTokenVault {

    /** Stores the token and returns the reference to put in the process message. Also removes expired rows. */
    String put(String tenantId, String paymentId, String token, Instant expiresAt);

    Optional<String> find(String tenantId, String tokenRef);

    void discard(String tenantId, String tokenRef);
}
