package com.horus.bap.paymentsbff.application.port.out;

import java.time.Instant;
import java.util.Map;

/** The step-up of iam (#372). The BFF only forwards: iam owns the challenge, the checks and the audit. */
public interface StepUpGateway {

    record Challenge(String challengeId, String action, String method, String status, Instant expiresAt, int attemptsRemaining,
                     Map<String, String> methodData) {
    }

    /** What the step-up method shows the customer out of band (dynamic linking): amount and masked payee. Any part may be null. */
    record Display(String currency, Long amountMinor, String payee) {
        public static final Display NONE = new Display(null, null, null);
    }

    record Issued(Challenge challenge, boolean replay) {
    }

    record Verified(String challengeId, String status, String stepUpToken, String authMethod, Instant tokenExpiresAt) {
    }

    Issued challenge(String tenantId, String customerId, String idempotencyKey, String action, String method, Map<String, String> binding,
                     Display display);

    Verified verify(String tenantId, String customerId, String idempotencyKey, String challengeId, String proof);

    /** iam refused, with its status and code; passed to the app unchanged. */
    class Refused extends RuntimeException {
        private final int status;
        private final String code;

        public Refused(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
