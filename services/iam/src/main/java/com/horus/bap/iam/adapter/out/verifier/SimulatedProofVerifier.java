package com.horus.bap.iam.adapter.out.verifier;

import com.horus.bap.iam.application.port.out.StepUpProofVerifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Demo verifier: every offered method passes with the one demo code from the environment. With no code configured it
 * refuses every proof (fails closed). Nothing is sent and nothing is stored.
 */
public class SimulatedProofVerifier implements StepUpProofVerifier {

    private final byte[] code;

    public SimulatedProofVerifier(String code) {
        this.code = code == null || code.isBlank() ? null : code.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public String issue(String tenantId, String partyId, String challengeId, String method) {
        return null;
    }

    @Override
    public boolean verify(String method, String proof, String state) {
        return code != null && proof != null && MessageDigest.isEqual(code, proof.getBytes(StandardCharsets.UTF_8));
    }
}
