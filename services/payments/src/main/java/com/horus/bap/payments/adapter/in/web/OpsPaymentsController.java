package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OpsDtos.Page;
import com.horus.bap.payments.application.port.in.TraceUseCase;
import com.horus.bap.payments.config.OpsAccess;
import java.time.Instant;
import java.time.format.DateTimeParseException;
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
 * Search a payment, see every step, export the evidence (#329, D-128). Names are masked in search, trace and export; an unmasked export
 * needs a checker and a reason. Opening a trace and exporting are audited with the person and the role.
 */
@RestController
class OpsPaymentsController {

    private final TraceUseCase trace;
    private final IdempotentExecutor idempotent;
    private final OpsAccess access;

    OpsPaymentsController(TraceUseCase trace, IdempotentExecutor idempotent, OpsAccess access) {
        this.trace = trace;
        this.idempotent = idempotent;
        this.access = access;
    }

    record ExportRequest(String reason, Boolean unmasked) {
    }

    record DecisionRequest(String decisionKey, String stage, String ruleSet, Integer ruleSetVersion, String ruleId, String outcome, String summary,
                           Instant publishedAt, Instant decidedAt) {
    }

    record DecisionAck(String paymentId, String decisionKey, boolean recorded) {
    }

    @GetMapping("/api/v1/ops/payments")
    @PreAuthorize(OpsAuth.READ)
    Page<TraceUseCase.Hit> search(@RequestParam(required = false) String partyId, @RequestParam(required = false) String reference,
                                  @RequestParam(required = false) Long amountMinor, @RequestParam(required = false) String currency,
                                  @RequestParam(required = false) String from, @RequestParam(required = false) String to,
                                  @RequestParam(required = false) String status, @RequestParam(required = false) String cursor,
                                  @RequestParam(defaultValue = "0") int limit) {
        TraceUseCase.SearchQuery q = new TraceUseCase.SearchQuery(partyId, reference, amountMinor, currency, instant("from", from),
                instant("to", to), status);
        var p = trace.search(Caller.current().tenantId(), q, cursor, limit);
        return new Page<>(p.data(), p.nextCursor());
    }

    @GetMapping("/api/v1/ops/payments/{paymentId}/trace")
    @PreAuthorize(OpsAuth.READ)
    TraceUseCase.Trace trace(@PathVariable String paymentId, Authentication auth) {
        return trace.trace(Caller.current().tenantId(), paymentId, access.actor(auth));
    }

    @PostMapping("/api/v1/ops/payments/{paymentId}:export-evidence")
    @PreAuthorize(OpsAuth.READ)
    ResponseEntity<TraceUseCase.Evidence> export(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                                 @RequestBody ExportRequest b, Authentication auth) {
        if (b == null || b.reason() == null || b.reason().isBlank()) {
            throw ProblemException.validation("reason", "a reason is required to export evidence");
        }
        Caller caller = Caller.current();
        var actor = access.actor(auth);
        boolean unmasked = Boolean.TRUE.equals(b.unmasked());
        if (unmasked) {
            // Unmasked names need the check scope as well as the checker role (least privilege). The body is never kept in the idempotency
            // table: a repeat of the same key builds the evidence again and is audited again, so no plain customer name rests there.
            if (auth.getAuthorities().stream().noneMatch(a -> "SCOPE_svc:payments.ops.check".equals(a.getAuthority()))) {
                throw new ProblemException(403, "UNMASKED_EXPORT_FORBIDDEN", "Forbidden", "An unmasked export needs the check scope and a checker.");
            }
            return ResponseEntity.ok(trace.exportEvidence(caller.tenantId(), paymentId, actor, b.reason(), true));
        }
        // The name changed with D-158: an answer stored under the earlier name is built again, so the file follows the present rule.
        return OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "exportMaskedEvidence", key,
                "export|" + paymentId + "|" + actor.id() + "|" + unmasked + "|" + b.reason(), 200, TraceUseCase.Evidence.class,
                () -> trace.exportEvidence(caller.tenantId(), paymentId, actor, b.reason(), unmasked)));
    }

    /** The process reports each rule decision with the rule set and version it took (D-022: payments cannot call upward to the process). */
    @PostMapping("/api/v1/payment-orders/{paymentId}/rule-decisions")
    @PreAuthorize(OpsAuth.TRACE_WRITE)
    ResponseEntity<DecisionAck> recordDecision(@PathVariable String paymentId, @RequestHeader("Idempotency-Key") String key,
                                               @RequestBody DecisionRequest b) {
        if (b == null || isBlank(b.decisionKey()) || isBlank(b.stage()) || isBlank(b.ruleSet()) || b.ruleSetVersion() == null
                || b.ruleSetVersion() < 1 || isBlank(b.outcome()) || b.decidedAt() == null) {
            throw ProblemException.validation("body", "decisionKey, stage, ruleSet, ruleSetVersion, outcome and decidedAt are required");
        }
        String tenant = Caller.current().tenantId();
        boolean fresh = trace.recordDecision(new TraceUseCase.RuleDecision(tenant, paymentId, b.decisionKey(), b.stage(), b.ruleSet(),
                b.ruleSetVersion(), b.ruleId(), b.outcome(), b.summary(), b.publishedAt(), b.decidedAt()));
        return ResponseEntity.status(fresh ? 201 : 200).body(new DecisionAck(paymentId, b.decisionKey(), fresh));
    }

    private static Instant instant(String field, String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(v);
        } catch (DateTimeParseException e) {
            throw ProblemException.validation(field, field + " must be a UTC date-time such as 2026-12-14T00:00:00Z");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
