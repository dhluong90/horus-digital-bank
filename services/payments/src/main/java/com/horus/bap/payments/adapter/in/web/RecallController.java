package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.RecallUseCase;
import com.horus.bap.payments.config.M4Properties;
import com.horus.bap.payments.domain.model.Recall;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Recall cases (#319, D-113). Three callers, three scopes: the customer through {@code payments-bff} (the customer in
 * {@code X-Customer-Id}, never in a body), the process that drives the case ({@code svc:payments.write}, no customer), and an
 * operator signed in as an operator (four eyes: never the customer who asked).
 */
@RestController
@RequestMapping("/api/v1/payment-recalls")
class RecallController {

    // A customer call is the BFF acting for a customer: a customer scope, or the service scope together with on-behalf. The process
    // call is the service scope alone: a token that may act for any customer (on-behalf) is never the process (An L3).
    private static final String CUSTOMER_WRITE = "hasAuthority('SCOPE_svc:payments.customer.write')"
            + " or (hasAuthority('SCOPE_svc:payments.write') and hasAuthority('SCOPE_svc:on-behalf'))";
    private static final String CUSTOMER_READ = "hasAuthority('SCOPE_svc:payments.customer.read')"
            + " or (hasAuthority('SCOPE_svc:payments.read') and hasAuthority('SCOPE_svc:on-behalf'))";
    private static final String PROCESS_READ = "hasAuthority('SCOPE_svc:payments.read') and !hasAuthority('SCOPE_svc:on-behalf')";
    private static final String PROCESS_WRITE = "hasAuthority('SCOPE_svc:payments.write') and !hasAuthority('SCOPE_svc:on-behalf')";
    private static final String OPERATOR = "hasAuthority('SCOPE_svc:payments.recall-approve') and @opsAccess.makerOrChecker(authentication)";
    private static final int MAX_REASON = 500;

    private final RecallUseCase recalls;
    private final IdempotentExecutor idempotent;
    private final M4Properties.Recall props;

    RecallController(RecallUseCase recalls, IdempotentExecutor idempotent, M4Properties.Recall props) {
        this.recalls = recalls;
        this.idempotent = idempotent;
        this.props = props;
    }

    record CreateRequest(String paymentId, String reason, String evidence, String stepUpToken) {
    }

    record DecisionRequest(String note, String reason) {
    }

    /** What the customer sees: the case and where it stands. Nobody else's name, no operator, no evidence. */
    record CaseDto(String recallId, String paymentId, String status, String reason, String caseReference, Instant requestedAt,
                   Instant decidedAt, Instant answeredAt) {
        static CaseDto of(Recall r) {
            return new CaseDto(r.recallId(), r.paymentId(), r.status().name(), r.reason(), r.caseReference(), r.requestedAt(),
                    r.decidedAt(), r.answeredAt());
        }
    }

    /** What the process needs to drive the case. */
    record StateDto(String recallId, String paymentId, String status, Instant requestedAt, Instant sentAt, Instant answeredAt) {
        static StateDto of(Recall r) {
            return new StateDto(r.recallId(), r.paymentId(), r.status().name(), r.requestedAt(), r.sentAt(), r.answeredAt());
        }
    }

    /** What an operator needs to decide. The evidence is the customer's own words; it is shown to the operator only. */
    record OperatorDto(String recallId, String paymentId, String partyId, String status, String reason, String evidence,
                       String caseReference, String checkerId, String decisionReason, String refusalCode, Instant requestedAt,
                       Instant decidedAt, Instant sentAt, Instant answeredAt, Dtos.MoneyDto amount, String creditorNameMasked,
                       String paymentType, Instant paidAt) {
        static OperatorDto of(Recall r, RecallUseCase.PaymentFacts p) {
            return new OperatorDto(r.recallId(), r.paymentId(), r.partyId(), r.status().name(), r.reason(), r.evidence(),
                    r.caseReference(), r.checkerId(), r.decisionReason(), r.refusalCode(), r.requestedAt(), r.decidedAt(), r.sentAt(),
                    r.answeredAt(), p == null ? null : Dtos.MoneyDto.of(p.amount()), p == null ? null : p.payeeMasked(),
                    p == null ? null : p.paymentType(), p == null ? null : p.paidAt());
        }
    }

    record OperatorList(List<OperatorDto> data) {
    }

    @PostMapping
    @PreAuthorize(CUSTOMER_WRITE)
    ResponseEntity<CaseDto> create(@RequestHeader("Idempotency-Key") String key,
                                   @RequestHeader(value = "X-Device-Id", required = false) String deviceId, @RequestBody CreateRequest b) {
        if (b == null || isBlank(b.paymentId()) || isBlank(b.reason())) {
            throw ProblemException.validation("body", "paymentId and reason are required");
        }
        if (b.stepUpToken() != null && b.stepUpToken().length() > 100) {
            throw ProblemException.validation("stepUpToken", "must be at most 100 characters");
        }
        Caller caller = Caller.current();
        String customer = caller.requireCustomer();
        // The step-up token is spent, never stored: it is not part of the fingerprint, so a replay returns the first case.
        String fingerprint = String.join("|", "createRecall", customer, b.paymentId(), b.reason(), String.valueOf(b.evidence()));
        Result<CaseDto> res = idempotent.execute(caller.tenantId(), "createRecall", key, fingerprint, 201, CaseDto.class,
                () -> CaseDto.of(recalls.request(new RecallUseCase.Request(caller.tenantId(), customer, b.paymentId().trim(),
                        b.reason().trim(), b.evidence(), key, Correlation.current(), b.stepUpToken(), deviceId))));
        return answer(res);
    }

    record ReasonDto(String code, String label) {
    }

    record ReasonList(List<ReasonDto> data, int maxEvidenceLength, int windowDays) {
    }

    /** The reasons the customer may choose, in listing order, with the limits of the form; the app lists no code of its own. */
    @GetMapping("/reasons")
    @PreAuthorize(CUSTOMER_READ)
    ReasonList reasons() {
        RecallUseCase.ReasonList l = recalls.reasons();
        return new ReasonList(l.reasons().stream().map(r -> new ReasonDto(r.code(), r.label())).toList(), l.maxEvidenceLength(),
                l.windowDays());
    }

    @GetMapping("/{recallId}")
    @PreAuthorize(CUSTOMER_READ)
    CaseDto get(@PathVariable String recallId) {
        Caller caller = Caller.current();
        return CaseDto.of(recalls.get(caller.tenantId(), caller.requireCustomer(), recallId));
    }

    @GetMapping(params = "paymentId")
    @PreAuthorize(CUSTOMER_READ)
    CaseDto ofPayment(@RequestParam String paymentId) {
        Caller caller = Caller.current();
        return recalls.latestForPayment(caller.tenantId(), caller.requireCustomer(), paymentId).map(CaseDto::of)
                .orElseThrow(() -> ProblemException.notFound("RECALL_NOT_FOUND", "No recall for payment " + paymentId + "."));
    }

    @GetMapping("/{recallId}/state")
    @PreAuthorize(PROCESS_READ)
    StateDto state(@PathVariable String recallId) {
        return StateDto.of(recalls.read(Caller.current().tenantId(), recallId));
    }

    @PostMapping("/{recallId}:send")
    @PreAuthorize(PROCESS_WRITE)
    StateDto send(@PathVariable String recallId, @RequestHeader("Idempotency-Key") String idempotencyKey) {
        return StateDto.of(recalls.send(Caller.current().tenantId(), recallId, Correlation.current()));
    }

    @GetMapping("/queue")
    @PreAuthorize(OPERATOR)
    OperatorList list(@RequestParam Recall.Status status, @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > 200) {
            throw ProblemException.validation("limit", "limit must be 1 to 200");
        }
        return new OperatorList(recalls.list(Caller.current().tenantId(), status, limit).stream().map(this::operatorDto).toList());
    }

    @GetMapping("/{recallId}/case")
    @PreAuthorize(OPERATOR)
    OperatorDto operatorView(@PathVariable String recallId) {
        return operatorDto(recalls.read(Caller.current().tenantId(), recallId));
    }

    @PostMapping("/{recallId}:approve")
    @PreAuthorize(OPERATOR)
    ResponseEntity<OperatorDto> approve(@RequestHeader("Idempotency-Key") String key, @PathVariable String recallId,
                                        @RequestBody(required = false) DecisionRequest b) {
        String note = b == null || b.note() == null ? null : b.note().strip();
        checkLength("note", note);
        Caller caller = Caller.current();
        RecallUseCase.Operator operator = operatorOf(caller);
        return answer(idempotent.execute(caller.tenantId(), "approveRecall", key, "approveRecall|" + recallId + "|" + note, 200,
                OperatorDto.class, () -> operatorDto(recalls.approve(caller.tenantId(), recallId, operator, note, Correlation.current()))));
    }

    @PostMapping("/{recallId}:reject")
    @PreAuthorize(OPERATOR)
    ResponseEntity<OperatorDto> reject(@RequestHeader("Idempotency-Key") String key, @PathVariable String recallId,
                                       @RequestBody DecisionRequest b) {
        String reason = b == null || b.reason() == null ? null : b.reason().strip();
        if (isBlank(reason)) {
            throw ProblemException.validation("reason", "reason is required");
        }
        checkLength("reason", reason);
        Caller caller = Caller.current();
        RecallUseCase.Operator operator = operatorOf(caller);
        return answer(idempotent.execute(caller.tenantId(), "rejectRecall", key, "rejectRecall|" + recallId + "|" + reason, 200,
                OperatorDto.class, () -> operatorDto(recalls.reject(caller.tenantId(), recallId, operator, reason, Correlation.current()))));
    }

    private OperatorDto operatorDto(Recall r) {
        return OperatorDto.of(r, recalls.paymentOf(r).orElse(null));
    }

    private static void checkLength(String field, String v) {
        if (v != null && v.length() > MAX_REASON) {
            throw ProblemException.validation(field, field + " must be at most " + MAX_REASON + " characters");
        }
    }

    /**
     * The operator and the customer identities the same person holds, from the token's linked-customer claim. A token with no such
     * claim gives {@code null}: the service cannot tell whether the operator is the customer who asked, so it refuses (An M1).
     */
    private RecallUseCase.Operator operatorOf(Caller caller) {
        String id = caller.subject() != null && !caller.subject().isBlank() ? caller.subject() : "unknown";
        Object claim = SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken t
                ? t.getToken().getClaim(props.linkedCustomerClaim()) : null;
        Set<String> linked = new LinkedHashSet<>();
        if (claim instanceof Collection<?> values) {
            values.forEach(v -> linked.add(String.valueOf(v).strip()));
        } else if (claim != null) {
            linked.add(String.valueOf(claim).strip());
        }
        linked.removeIf(String::isEmpty);
        if (linked.isEmpty()) {
            return new RecallUseCase.Operator(id, null);
        }
        linked.remove(props.noLinkMarker()); // the marker alone leaves an empty set: the operator is no customer
        return new RecallUseCase.Operator(id, Set.copyOf(linked));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static <T> ResponseEntity<T> answer(Result<T> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
