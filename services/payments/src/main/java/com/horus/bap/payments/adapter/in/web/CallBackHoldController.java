package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.CallBackHoldUseCase;
import com.horus.bap.payments.application.port.in.CallBackHoldUseCase.Decide;
import com.horus.bap.payments.application.port.in.CallBackHoldUseCase.Open;
import com.horus.bap.payments.domain.model.CallBackHold;
import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Call-back holds (#304, D-105). {@code payment-process} opens and settles a hold with {@code svc:payments.write}. An operator lists,
 * reads, releases or cancels one with {@code svc:payments.callback-ops}, a scope no BFF client holds (D-101); the operator is the
 * subject of the token and is written to the audit trail. The tenant is always the token's, never a body field.
 */
@RestController
@RequestMapping("/api/v1/callback-holds")
class CallBackHoldController {

    private static final String PROCESS = "hasAuthority('SCOPE_svc:payments.write')";
    private static final String OPERATOR = "hasAuthority('SCOPE_svc:payments.callback-ops') and @operatorSession.allows(authentication)";
    private static final String OPERATOR_READ = "hasAuthority('SCOPE_svc:payments.callback-ops')" + OpsAuth.BY_MAKER_OR_CHECKER;
    private static final int MAX_LIST = 200;
    private static final int MAX_REASON = 500;

    private final CallBackHoldUseCase holds;
    private final IdempotentExecutor idempotent;

    CallBackHoldController(CallBackHoldUseCase holds, IdempotentExecutor idempotent) {
        this.holds = holds;
        this.idempotent = idempotent;
    }

    record MoneyDto(String currency, long amountMinor) {
    }

    record OpenRequest(String paymentId, String partyId, String reservationId, MoneyDto amount, Integer score, List<String> signals,
                       Instant callBackBy, Instant holdExpiresAt) {
    }

    record DecisionRequest(String reason) {
    }

    /** What the process needs: the state and the two times. No score, no signal. */
    record HoldState(String paymentId, String status, Instant heldAt, Instant callBackBy, Instant holdExpiresAt, Instant decidedAt) {
        static HoldState of(CallBackHold h) {
            return new HoldState(h.paymentId(), h.status().name(), h.heldAt(), h.callBackBy(), h.holdExpiresAt(), h.decidedAt());
        }
    }

    /** What an operator needs to make the call: who, how much, what scored and what was decided. Never returned to a customer channel. */
    record HoldDetail(String paymentId, String partyId, MoneyDto amount, int score, List<String> signals, String status, Instant heldAt,
                      Instant callBackBy, Instant holdExpiresAt, Instant decidedAt, String decidedBy, String decisionReason) {
        static HoldDetail of(CallBackHold h) {
            return new HoldDetail(h.paymentId(), h.partyId(), new MoneyDto(h.amount().currency().getCurrencyCode(), h.amount().minorUnits()),
                    h.score(), h.signals(), h.status().name(), h.heldAt(), h.callBackBy(), h.holdExpiresAt(), h.decidedAt(), h.decidedBy(),
                    h.decisionReason());
        }
    }

    record HoldList(List<HoldDetail> data) {
    }

    @PostMapping
    @PreAuthorize(PROCESS)
    ResponseEntity<HoldState> open(@RequestHeader("Idempotency-Key") String key, @RequestBody OpenRequest b) {
        if (b == null || isBlank(b.paymentId())) {
            throw ProblemException.validation("paymentId", "paymentId is required");
        }
        if (isBlank(b.partyId())) {
            throw ProblemException.validation("partyId", "partyId is required");
        }
        if (b.amount() == null || b.amount().currency() == null || b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount", "amount must be positive with a currency");
        }
        if (b.score() == null || b.score() < 0 || b.score() > 100) {
            throw ProblemException.validation("score", "score must be 0 to 100");
        }
        if (b.callBackBy() == null || b.holdExpiresAt() == null) {
            throw ProblemException.validation("callBackBy", "callBackBy and holdExpiresAt are required");
        }
        if (b.callBackBy().isAfter(b.holdExpiresAt())) {
            throw ProblemException.validation("callBackBy", "callBackBy cannot be after holdExpiresAt");
        }
        Caller caller = Caller.current();
        String fingerprint = String.join("|", "openCallBackHold", b.paymentId(), b.partyId(), String.valueOf(b.reservationId()),
                b.amount().currency(), String.valueOf(b.amount().amountMinor()), String.valueOf(b.score()), b.callBackBy().toString(),
                b.holdExpiresAt().toString());
        Result<HoldState> res = idempotent.execute(caller.tenantId(), "openCallBackHold", key, fingerprint, 201, HoldState.class, () -> {
            try {
                return HoldState.of(holds.open(new Open(caller.tenantId(), b.paymentId(), b.partyId(), b.reservationId(),
                        Money.ofMinor(b.amount().currency(), b.amount().amountMinor()), b.score(), b.signals(), b.callBackBy(),
                        b.holdExpiresAt(), actorOf(caller), Correlation.current())));
            } catch (IllegalArgumentException e) {
                throw ProblemException.validation("holdExpiresAt", e.getMessage());
            }
        });
        return answer(res);
    }

    @PostMapping("/{paymentId}:settle")
    @PreAuthorize(PROCESS)
    HoldState settle(@RequestHeader(value = "Idempotency-Key", required = false) String key, @PathVariable String paymentId) {
        return HoldState.of(holds.settle(Caller.current().tenantId(), paymentId, Correlation.current()));
    }

    @GetMapping
    @PreAuthorize(OPERATOR_READ)
    HoldList list(@RequestParam(required = false) CallBackHold.Status status, @RequestParam(defaultValue = "50") int limit) {
        if (limit < 1 || limit > MAX_LIST) {
            throw ProblemException.validation("limit", "limit must be 1 to " + MAX_LIST);
        }
        return new HoldList(holds.list(Caller.current().tenantId(), status, limit).stream().map(HoldDetail::of).toList());
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize(OPERATOR_READ)
    HoldDetail get(@PathVariable String paymentId) {
        return HoldDetail.of(holds.get(Caller.current().tenantId(), paymentId));
    }

    @PostMapping("/{paymentId}:release")
    @PreAuthorize(OPERATOR)
    ResponseEntity<HoldDetail> release(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId,
                                       @RequestBody(required = false) DecisionRequest b) {
        return decide("releaseCallBackHold", key, paymentId, b, false);
    }

    @PostMapping("/{paymentId}:cancel")
    @PreAuthorize(OPERATOR)
    ResponseEntity<HoldDetail> cancel(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId,
                                      @RequestBody DecisionRequest b) {
        return decide("cancelCallBackHold", key, paymentId, b, true);
    }

    private ResponseEntity<HoldDetail> decide(String operation, String key, String paymentId, DecisionRequest b, boolean reasonRequired) {
        String reason = b == null || b.reason() == null ? null : b.reason().trim();
        if (reasonRequired && isBlank(reason)) {
            throw ProblemException.validation("reason", "reason is required");
        }
        if (reason != null && reason.length() > MAX_REASON) {
            throw ProblemException.validation("reason", "reason must be at most " + MAX_REASON + " characters");
        }
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<HoldDetail> res = idempotent.execute(caller.tenantId(), operation, key, operation + "|" + paymentId + "|" + reason, 200,
                HoldDetail.class, () -> {
                    Decide c = new Decide(caller.tenantId(), paymentId, reason, actor, caller.customerId(), Correlation.current());
                    return HoldDetail.of(reasonRequired ? holds.cancel(c) : holds.release(c));
                });
        return answer(res);
    }

    private static String actorOf(Caller caller) {
        return caller.subject() != null && !caller.subject().isBlank() ? caller.subject() : "unknown";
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
