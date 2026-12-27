package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase.Decide;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase.Operator;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase.Propose;
import com.horus.bap.payments.application.port.in.HeldPaymentUseCase.Step;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.config.OpsAccess;
import com.horus.bap.payments.domain.model.HeldPaymentDecision;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Outcome;
import com.horus.bap.payments.domain.model.HeldPaymentDecision.Status;
import java.time.Instant;
import java.util.Arrays;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Two people decide a payment held for a check (D-148, D-149). Each route checks the scope and the role of the signed-in person; the person is
 * always the token's, never a field of a body.
 */
@RestController
@RequestMapping("/api/v1/held-payment-decisions")
class HeldPaymentController {

    private static final int MAX_REASON = 500; // the contract's maxLength
    private static final int MAX_PAGE = 200;

    private final HeldPaymentUseCase decisions;
    private final IdempotentExecutor idempotent;
    private final OpsAccess access;
    private final M4Properties.Recall linkProps;

    HeldPaymentController(HeldPaymentUseCase decisions, IdempotentExecutor idempotent, OpsAccess access, M4Properties.Recall linkProps) {
        this.decisions = decisions;
        this.idempotent = idempotent;
        this.access = access;
        this.linkProps = linkProps;
    }

    record ProposeRequest(String paymentId, String outcome, String reason) {
    }

    record RejectRequest(String reason) {
    }

    record DecisionDto(String decisionId, String paymentId, String outcome, String status, String reason, String proposedBy,
                       String proposedByName, Instant proposedAt, String decidedBy, String decidedByName, Instant decidedAt,
                       String decisionReason, Instant heldAt, Instant holdEndsAt, Long secondsLeft, Boolean nameCheckEnded,
                       long version) {
        static DecisionDto of(HeldPaymentUseCase.View v) {
            HeldPaymentDecision d = v.decision();
            return new DecisionDto(d.decisionId(), d.paymentId(), d.outcome().name(), d.status().name(), d.reason(), d.proposedBy().id(),
                    d.proposedBy().name(), d.proposedAt(), d.decidedBy() == null ? null : d.decidedBy().id(),
                    d.decidedBy() == null ? null : d.decidedBy().name(), d.decidedAt(), d.decisionReason(), d.heldAt(), d.holdEndsAt(),
                    v.secondsLeft(), v.nameCheckEnded(), d.version());
        }
    }

    @PostMapping
    @PreAuthorize(OpsAuth.HELD_COMMAND)
    ResponseEntity<DecisionDto> propose(@RequestHeader("Idempotency-Key") String key, @RequestBody ProposeRequest b, Authentication auth) {
        String tenant = Caller.current().tenantId();
        Operator maker = operator(auth);
        return decisions.recordingRefusals(() -> {
            decisions.requireRole(tenant, Step.PROPOSE, b.paymentId(), maker);
            String paymentId = text("paymentId", b.paymentId(), 64);
            Outcome outcome = oneOf(Outcome.class, "outcome", text("outcome", b.outcome(), 64));
            String reason = text("reason", b.reason(), MAX_REASON);
            return answer(idempotent.execute(tenant, "proposeHeldPaymentDecision", key,
                    String.join("|", "propose", maker.person().id(), paymentId, outcome.name(), reason), 201, DecisionDto.class,
                    () -> DecisionDto.of(decisions.propose(new Propose(tenant, paymentId, outcome, reason, maker, Correlation.current())))));
        });
    }

    @GetMapping
    @PreAuthorize(OpsAuth.HELD_READ)
    OpsDtos.Page<DecisionDto> list(@RequestParam(required = false) String status, @RequestParam(required = false) String paymentId,
                                   @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "25") int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw ProblemException.validation("limit", "limit must be 1 to " + MAX_PAGE);
        }
        Status s = isBlank(status) ? null : oneOf(Status.class, "status", status);
        return OpsDtos.Page.of(decisions.list(Caller.current().tenantId(), s, isBlank(paymentId) ? null : paymentId, cursor, limit),
                DecisionDto::of);
    }

    @GetMapping("/{decisionId}")
    @PreAuthorize(OpsAuth.HELD_READ)
    ResponseEntity<DecisionDto> get(@PathVariable String decisionId) {
        DecisionDto dto = DecisionDto.of(decisions.get(Caller.current().tenantId(), decisionId));
        return ResponseEntity.ok().eTag(etag(dto)).body(dto);
    }

    @PostMapping("/{decisionId}:approve")
    @PreAuthorize(OpsAuth.HELD_COMMAND)
    ResponseEntity<DecisionDto> approve(@PathVariable String decisionId, @RequestHeader("Idempotency-Key") String key,
                                        @RequestHeader(value = "If-Match", required = false) String ifMatch, Authentication auth) {
        String tenant = Caller.current().tenantId();
        Operator checker = operator(auth);
        return decisions.recordingRefusals(() -> {
            decisions.requireRole(tenant, Step.APPROVE, decisionId, checker);
            long expected = BlockVersion.parse(ifMatch);
            return answer(idempotent.execute(tenant, "approveHeldPaymentDecision", key,
                    String.join("|", "approve", checker.person().id(), decisionId, String.valueOf(expected)), 200, DecisionDto.class,
                    () -> DecisionDto.of(decisions.approve(new Decide(tenant, decisionId, expected, null, checker, Correlation.current())))));
        });
    }

    @PostMapping("/{decisionId}:reject")
    @PreAuthorize(OpsAuth.HELD_COMMAND)
    ResponseEntity<DecisionDto> reject(@PathVariable String decisionId, @RequestHeader("Idempotency-Key") String key,
                                       @RequestHeader(value = "If-Match", required = false) String ifMatch, @RequestBody RejectRequest b,
                                       Authentication auth) {
        String tenant = Caller.current().tenantId();
        Operator checker = operator(auth);
        return decisions.recordingRefusals(() -> {
            decisions.requireRole(tenant, Step.REJECT, decisionId, checker);
            long expected = BlockVersion.parse(ifMatch);
            String reason = text("reason", b.reason(), MAX_REASON);
            return answer(idempotent.execute(tenant, "rejectHeldPaymentDecision", key,
                    String.join("|", "reject", checker.person().id(), decisionId, String.valueOf(expected), reason), 200, DecisionDto.class,
                    () -> DecisionDto.of(decisions.reject(new Decide(tenant, decisionId, expected, reason, checker, Correlation.current())))));
        });
    }

    /** The caller, whatever the role. {@code requireRole} runs before the request is checked and before a stored answer can be replayed. */
    private Operator operator(Authentication auth) {
        return new Operator(access.operator(auth), LinkedCustomers.ofCaller(linkProps));
    }

    private static String text(String field, String value, int max) {
        if (isBlank(value)) {
            throw ProblemException.validation(field, field + " is required");
        }
        String v = value.strip();
        if (v.length() > max) {
            throw ProblemException.validation(field, field + " must be at most " + max + " characters");
        }
        return v;
    }

    private static <E extends Enum<E>> E oneOf(Class<E> type, String field, String value) {
        try {
            return Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation(field, field + " must be one of " + Arrays.toString(type.getEnumConstants()));
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String etag(DecisionDto d) {
        return "\"" + d.version() + "\"";
    }

    private static ResponseEntity<DecisionDto> answer(Result<DecisionDto> r) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(r.status()).eTag(etag(r.body()));
        if (r.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(r.body());
    }
}
