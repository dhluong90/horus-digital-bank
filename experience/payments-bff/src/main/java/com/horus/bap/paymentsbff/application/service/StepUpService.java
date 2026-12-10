package com.horus.bap.paymentsbff.application.service;

import com.horus.bap.paymentsbff.application.port.in.StepUps;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Verified;
import java.util.Map;

/** Forwards to iam. No rule and no state here (service catalogue 2.2). */
public class StepUpService implements StepUps {

    private final StepUpGateway iam;

    public StepUpService(StepUpGateway iam) {
        this.iam = iam;
    }

    @Override
    public Issued challenge(String tenantId, String customerId, String idempotencyKey, String action, String method, Map<String, String> binding) {
        return iam.challenge(tenantId, customerId, idempotencyKey, action, method, binding);
    }

    @Override
    public Verified verify(String tenantId, String customerId, String idempotencyKey, String challengeId, String proof) {
        return iam.verify(tenantId, customerId, idempotencyKey, challengeId, proof);
    }
}
