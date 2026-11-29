package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.in.RepairStubSteps;
import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import java.util.Map;

/** Marks the payment case stage as {@code REPAIR} when a gateway falls through to the repair stub. */
public class RepairStubService implements RepairStubSteps {

    private final CaseStore cases;

    public RepairStubService(CaseStore cases) {
        this.cases = cases;
    }

    @Override
    public Map<String, Object> parkForRepair(String tenantId, String paymentId, String stage) {
        if (paymentId != null && !paymentId.isBlank()) {
            cases.find(tenantId, paymentId)
                    .filter(c -> !c.isFinished())
                    .ifPresent(c -> cases.update(c.withStage("REPAIR")));
        }
        return Map.of(
                "status", "REPAIR_STUB",
                "stage", stage == null || stage.isBlank() ? "REPAIR" : stage);
    }
}
