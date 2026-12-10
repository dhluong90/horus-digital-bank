package com.horus.bap.iam.application.port.out;

import com.horus.bap.iam.domain.model.StepUpDisplay;
import java.util.Map;

/**
 * The step-up method behind a challenge (SPI, ADR-0010). A bank declares its own bean, for example an SMS gateway or a
 * Keycloak passkey adapter. The simulated verifier exists only under the {@code simulator} profile; without a verifier
 * outside that profile iam refuses to start.
 *
 * <p>Wait-state rule: {@link #prepare} runs inside the database transaction and must not do network I/O; {@link #deliver}
 * runs after the commit; {@link #verify} runs with no transaction and no row lock held.
 */
public interface StepUpProofVerifier {

    /** The challenge the method works for, with what the customer must be shown (amount and payee). */
    record Context(String tenantId, String partyId, String challengeId, String action, String method, StepUpDisplay display) {
    }

    /**
     * @param storedState     opaque state kept with the challenge, for example a code hash; may be null
     * @param deliveryPayload transient value for {@link #deliver}, for example the code to send; never stored
     * @param methodData      data the app needs to run the method, for example a passkey challenge nonce; may be empty
     */
    record Prepared(String storedState, String deliveryPayload, Map<String, String> methodData) {
        public Prepared {
            methodData = methodData == null ? Map.of() : Map.copyOf(methodData);
        }
    }

    /** Prepares a new challenge. No network I/O: it runs inside the database transaction. */
    Prepared prepare(Context context);

    /** Sends what the customer needs, for example an SMS with the code, the amount and the payee. Runs after the commit. */
    void deliver(Context context, String deliveryPayload);

    /** True when the proof passes. Runs with no lock held; must compare in constant time. */
    boolean verify(String method, String proof, String storedState);
}
