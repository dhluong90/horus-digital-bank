package com.horus.bap.paymentprocess.adapter.in.process;

import com.horus.bap.paymentprocess.application.port.in.EligibilitySteps;
import com.horus.bap.paymentprocess.domain.model.SubprocessResult;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import io.github.dhluong90.bpm.process.spi.AdapterResult;
import io.github.dhluong90.bpm.process.spi.HandlerResult;
import io.github.dhluong90.bpm.process.spi.ServiceAdapter;
import io.github.dhluong90.bpm.process.spi.ServiceCall;
import io.github.dhluong90.bpm.process.spi.ServiceTaskHandler;
import java.util.Map;

/** Process adapters and local handlers wiring reusable payment subprocesses to application ports. */
public final class SubprocessProcessSteps {

    private SubprocessProcessSteps() {
    }

    /** Local step returning the standard skipped {@link SubprocessResult} when {@code stageEnabled} is false. */
    public static ServiceTaskHandler skipped() {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "subprocess.skipped";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                return HandlerResult.completed(SubprocessResult.skipped().toMap());
            }
        };
    }

    /** Remote step calling the customer service for party payment facts. */
    public static ServiceAdapter partyFacts(EligibilitySteps steps) {
        return new ServiceAdapter() {
            @Override
            public String name() {
                return "customer.partyFacts";
            }

            @Override
            public AdapterResult execute(AdapterCall call) {
                ProcessStepSupport.stepKey(call, "pay-eligibility-v1", "party-facts");
                Map<String, Object> in = call.inputs();
                var view = steps.fetchPartyFacts(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.str(in, "partyId"),
                        ProcessStepSupport.str(in, "channel"));
                return AdapterResult.completed(view.toMap());
            }
        };
    }

    /** Local step assembling the canonical eligibility {@link SubprocessResult}. */
    public static ServiceTaskHandler eligibilityResult(EligibilitySteps steps) {
        return new ServiceTaskHandler() {
            @Override
            public String name() {
                return "eligibility.buildResult";
            }

            @Override
            public HandlerResult handle(ServiceCall call) {
                Map<String, Object> in = call.inputs();
                SubprocessResult result = steps.buildEligibilityResult(
                        ProcessStepSupport.tenantId(call),
                        ProcessStepSupport.bool(in, "found", false),
                        ProcessStepSupport.str(in, "decisionId"),
                        ProcessStepSupport.str(in, "outcome"),
                        ProcessStepSupport.str(in, "reasonCode"),
                        ProcessStepSupport.str(in, "segment"),
                        ProcessStepSupport.str(in, "kycState"));
                return HandlerResult.completed(result.toMap());
            }
        };
    }
}
