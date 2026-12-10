package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.in.StepUps;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Challenge;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Issued;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway.Verified;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The "Confirm it's you" sheet (screens 22, 43, 48): start a step-up and verify it. The tenant and customer come from the token. */
@RestController
@RequestMapping("/v1/payments/step-ups")
class StepUpController {

    private final StepUps stepUps;

    StepUpController(StepUps stepUps) {
        this.stepUps = stepUps;
    }

    record ChallengeRequest(String action, String method, Map<String, String> binding) {
    }

    record VerifyRequest(String proof) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<Challenge> challenge(@RequestHeader("Idempotency-Key") String key, @RequestBody ChallengeRequest b) {
        if (b == null || b.action() == null || b.action().isBlank() || b.binding() == null || b.binding().isEmpty()) {
            throw ProblemException.validation("body", "action and binding are required");
        }
        Caller caller = Caller.current();
        Issued issued = stepUps.challenge(caller.tenantId(), caller.requireCustomer(), key, b.action(), b.method(), b.binding());
        ResponseEntity.BodyBuilder out = ResponseEntity.status(issued.replay() ? 200 : 201);
        if (issued.replay()) {
            out.header("Idempotency-Replayed", "true");
        }
        return out.body(issued.challenge());
    }

    @PostMapping("/{challengeId}/verify")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    Verified verify(@RequestHeader("Idempotency-Key") String key, @PathVariable String challengeId, @RequestBody VerifyRequest b) {
        if (b == null || b.proof() == null || b.proof().isBlank()) {
            throw ProblemException.validation("proof", "is required");
        }
        Caller caller = Caller.current();
        return stepUps.verify(caller.tenantId(), caller.requireCustomer(), key, challengeId, b.proof());
    }
}
