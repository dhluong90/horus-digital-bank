package com.horus.bap.paymentprocess.application.port.out;

import java.time.Instant;
import java.util.Optional;

/**
 * Holds a scanned SGQR payload between the route that received it and the one process step that hands it to payments, so the case,
 * the process variables and the job inputs only ever carry an opaque reference. The row is removed as soon as payments has answered
 * (accepted or refused), and by its expiry if an instance is interrupted.
 */
public interface QrPayloadVault {

    /** Stores the payload and returns the reference. Also removes expired rows. */
    String put(String tenantId, String paymentId, String payload, Instant expiresAt);

    Optional<String> find(String tenantId, String qrRef);

    void discard(String tenantId, String qrRef);
}
