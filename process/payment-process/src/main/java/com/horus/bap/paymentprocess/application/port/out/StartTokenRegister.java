package com.horus.bap.paymentprocess.application.port.out;

import java.time.Instant;

/** The single-use mark of a start token's jti, and the audit of each refusal (#455). */
public interface StartTokenRegister {

    /** Marks the jti used for the tenant. False when it was already used: the token is a replay. Expired marks are removed. */
    boolean consume(String tenantId, String jti, Instant retainUntil);

    /** Keeps one refusal. Never gets the token. */
    void recordRefusal(String tenantId, String reason, String azp, String customerId, String jti);
}
