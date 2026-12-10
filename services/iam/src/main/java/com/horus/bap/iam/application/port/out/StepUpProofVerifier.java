package com.horus.bap.iam.application.port.out;

/**
 * The step-up method behind a challenge (SPI). The default is a simulated verifier for demos; a bank replaces it with an
 * SMS gateway or a Keycloak passkey adapter by declaring its own bean.
 */
public interface StepUpProofVerifier {

    /**
     * Starts the method for a new challenge, for example by sending an SMS code.
     *
     * @return opaque state to keep with the challenge (for example a code hash), or null
     */
    String issue(String tenantId, String partyId, String challengeId, String method);

    /** True when the proof the customer gave passes. Must compare in constant time. */
    boolean verify(String method, String proof, String state);
}
