package com.horus.bap.iam.adapter.out.verifier;

import com.horus.bap.iam.application.port.out.StepUpProofVerifier;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

/**
 * Demo verifier, registered only under the {@code simulator} profile (SimulatorGuard). Every offered method passes with
 * the one demo code from the environment; with no code it refuses every proof. Nothing is sent and nothing is stored.
 */
public class SimulatedProofVerifier implements StepUpProofVerifier {

    private final byte[] code;

    public SimulatedProofVerifier(String code) {
        this.code = code == null || code.isBlank() ? null : code.getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public Prepared prepare(Context context) {
        return new Prepared(null, null, Map.of());
    }

    @Override
    public void deliver(Context context, String deliveryPayload) {
        // A real SMS adapter sends the code with context.display(): the amount and the masked payee.
    }

    @Override
    public boolean verify(String method, String proof, String state) {
        return code != null && proof != null && MessageDigest.isEqual(code, proof.getBytes(StandardCharsets.UTF_8));
    }
}
