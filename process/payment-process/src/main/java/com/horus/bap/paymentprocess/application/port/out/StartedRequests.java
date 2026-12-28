package com.horus.bap.paymentprocess.application.port.out;

import java.util.Optional;

/** The request keys kept for the start of a payment. A read; it never claims, completes or frees a key. */
public interface StartedRequests {

    /** What is kept under the key. */
    record Kept(boolean answered, String paymentId) {
    }

    /** Empty when the key was never used by this customer. */
    Optional<Kept> find(String tenantId, String operation, String requestKey);
}
