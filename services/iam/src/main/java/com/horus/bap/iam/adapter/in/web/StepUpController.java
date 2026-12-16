package com.horus.bap.iam.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.iam.application.port.in.StepUpUseCase;
import com.horus.bap.iam.application.port.in.StepUpUseCase.Actor;
import com.horus.bap.iam.application.port.in.StepUpUseCase.Challenge;
import com.horus.bap.iam.application.port.in.StepUpUseCase.Consumed;
import com.horus.bap.iam.application.port.in.StepUpUseCase.Verified;
import com.horus.bap.iam.domain.model.StepUpBinding;
import com.horus.bap.iam.domain.model.StepUpDisplay;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer step-up (G5). Called by a channel BFF or an acting service with its own token and the customer in the
 * on-behalf headers; the tenant and the customer come from there only (AP-17).
 */
@RestController
@RequestMapping("/api/v1/step-ups")
class StepUpController {

    private final StepUpUseCase stepUps;
    private final IdempotentExecutor idempotent;

    StepUpController(StepUpUseCase stepUps, IdempotentExecutor idempotent) {
        this.stepUps = stepUps;
        this.idempotent = idempotent;
    }

    record Amount(String currency, Long amountMinor) {
    }

    record Display(Amount amount, String payee) {
    }

    record ChallengeRequest(String action, String method, Map<String, String> binding, Display display) {
    }

    record VerifyRequest(String proof) {
    }

    record ConsumeRequest(String stepUpToken, String action, Map<String, String> binding) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:iam.write')")
    ResponseEntity<Challenge> challenge(@RequestHeader("Idempotency-Key") String key, @RequestBody ChallengeRequest body) {
        if (body == null) {
            throw new ProblemException(400, "MALFORMED_REQUEST", "Malformed request", "The request body is required.",
                    java.util.List.of(new com.horus.bap.commons.web.ProblemBody.Violation("body", "REQUIRED", "The request body is required.")));
        }
        Actor actor = actor();
        String idempotencyKey = requireKey(key);
        StepUpBinding binding = binding(body.action(), body.binding());
        StepUpDisplay display = display(body.display());
        // Keyed fingerprint: no binding fact or display value lands in the idempotency table (L1).
        String requestText = stepUps.requestFingerprint("challenge|" + actor.partyId() + "|" + body.method() + "|"
                + binding.canonical("request") + "|" + display);
        stepUps.admit(actor);
        var result = idempotent.execute(actor.tenantId(), "step-up-challenge", idempotencyKey, requestText, 201, Challenge.class,
                () -> stepUps.challenge(actor, binding, body.method(), display));
        ResponseEntity.BodyBuilder out = ResponseEntity.status(result.status());
        if (result.replay()) {
            out.header("Idempotency-Replayed", "true");
        }
        return out.body(result.body());
    }

    @PostMapping("/{challengeId}/verify")
    @PreAuthorize("hasAuthority('SCOPE_svc:iam.write')")
    Verified verify(@RequestHeader("Idempotency-Key") String key, @PathVariable String challengeId, @RequestBody VerifyRequest body) {
        if (body == null || body.proof() == null || body.proof().isBlank() || body.proof().length() > 4096) {
            throw ProblemException.validation("proof", "is required, up to 4096 characters");
        }
        requireKey(key);
        return stepUps.verify(actor(), challengeId, body.proof());
    }

    /** Only acting services hold this scope; a channel BFF does not, so it cannot burn the token it relays (M2). */
    @PostMapping("/consume")
    @PreAuthorize("hasAuthority('SCOPE_svc:iam.step-up.consume')")
    Consumed consume(@RequestHeader("Idempotency-Key") String key, @RequestBody ConsumeRequest body) {
        if (body == null || body.stepUpToken() == null || body.stepUpToken().isBlank() || body.stepUpToken().length() > 100) {
            throw ProblemException.validation("stepUpToken", "is required, up to 100 characters");
        }
        return stepUps.consume(actor(), body.stepUpToken(), binding(body.action(), body.binding()), requireKey(key));
    }

    private static Actor actor() {
        Caller caller = Caller.current();
        return new Actor(caller.tenantId(), caller.requireCustomer(), caller.subject(), Correlation.current());
    }

    private static StepUpBinding binding(String action, Map<String, String> facts) {
        try {
            return new StepUpBinding(action, facts);
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation(action == null ? "action" : "binding", e.getMessage());
        }
    }

    private static StepUpDisplay display(Display d) {
        if (d == null) {
            return StepUpDisplay.NONE;
        }
        try {
            return new StepUpDisplay(d.amount() == null ? null : d.amount().currency(),
                    d.amount() == null ? null : d.amount().amountMinor(), d.payee());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("display", e.getMessage());
        }
    }

    private static String requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > 64) {
            throw ProblemException.validation("Idempotency-Key", "is required, 1 to 64 characters");
        }
        return key;
    }
}
