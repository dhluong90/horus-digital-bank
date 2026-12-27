package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.BankLimitCapDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BankLimitCapListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BankLimitChangeDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BankLimitChangeListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ProposeBankLimitChangeRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.RejectBankLimitChangeRequest;
import com.horus.bap.payments.application.port.in.BankLimitUseCase;
import com.horus.bap.payments.application.port.in.BankLimitUseCase.Approve;
import com.horus.bap.payments.application.port.in.BankLimitUseCase.Propose;
import com.horus.bap.payments.application.port.in.BankLimitUseCase.Reject;
import com.horus.bap.payments.domain.model.BankLimitChangeStatus;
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

/** Bank caps per payment type: one operator proposes, a checker approves or rejects (#299, D-150). */
@RestController
@RequestMapping("/api/v1")
class BankLimitController {

    /** A service token with the scope, or an operator who signed in through the operator client (D-101: caps are scripted with the two operators). */
    private static final String READ_AUTH = "hasAuthority('SCOPE_svc:payments.read') or (hasAuthority('SCOPE_payments:operator') and @operatorSession.allows(authentication))";
    private static final String WRITE_AUTH = "hasAuthority('SCOPE_svc:payments.write') or (hasAuthority('SCOPE_payments:operator') and @operatorSession.allows(authentication))";
    private static final String DECIDE_AUTH = "hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_payments:operator')" + OpsAuth.BY_CHECKER;

    private final BankLimitUseCase caps;
    private final IdempotentExecutor idempotent;

    BankLimitController(BankLimitUseCase caps, IdempotentExecutor idempotent) {
        this.caps = caps;
        this.idempotent = idempotent;
    }

    @PostMapping("/bank-limit-changes")
    @PreAuthorize(WRITE_AUTH)
    ResponseEntity<BankLimitChangeDto> propose(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody ProposeBankLimitChangeRequest b
    ) {
        if (b == null || isBlank(b.limitType())) {
            throw ProblemException.validation("limitType", "limitType is required");
        }
        if (isBlank(b.reason())) {
            throw ProblemException.validation("reason", "reason is required");
        }
        Money daily = money(b.dailyLimit(), "dailyLimit");
        Money perPayment = money(b.perPaymentLimit(), "perPaymentLimit");
        if (!daily.currency().equals(perPayment.currency())) {
            throw ProblemException.validation("perPaymentLimit.currency", "must match the daily limit currency");
        }
        if (perPayment.minorUnits() > daily.minorUnits()) {
            throw ProblemException.validation("perPaymentLimit", "cannot exceed the daily limit");
        }
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        String fingerprint = String.join("|", "proposeBankLimit", b.limitType().trim(), String.valueOf(b.channel()),
            daily.currency().getCurrencyCode(), String.valueOf(daily.minorUnits()), String.valueOf(perPayment.minorUnits()),
            b.reason().trim());
        Result<BankLimitChangeDto> res = idempotent.execute(caller.tenantId(), "proposeBankLimit", key, fingerprint, 201,
            BankLimitChangeDto.class, () -> BankLimitChangeDto.of(caps.propose(new Propose(caller.tenantId(),
                b.limitType(), b.channel(), daily, perPayment, b.reason(), actor, Correlation.current()))));
        return answer(res);
    }

    @GetMapping("/bank-limit-changes")
    @PreAuthorize(READ_AUTH)
    BankLimitChangeListDto list(@RequestParam(required = false) BankLimitChangeStatus status) {
        return new BankLimitChangeListDto(caps.list(Caller.current().tenantId(), status).stream()
            .map(BankLimitChangeDto::of).toList());
    }

    @GetMapping("/bank-limit-changes/{changeId}")
    @PreAuthorize(READ_AUTH)
    ResponseEntity<BankLimitChangeDto> get(@PathVariable String changeId) {
        BankLimitChangeDto dto = BankLimitChangeDto.of(caps.get(Caller.current().tenantId(), changeId));
        return ResponseEntity.ok().eTag(etag(dto.version())).body(dto);
    }

    @PostMapping("/bank-limit-changes/{changeId}:approve")
    @PreAuthorize(DECIDE_AUTH)
    ResponseEntity<BankLimitChangeDto> approve(
        @PathVariable String changeId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch
    ) {
        long expected = parseIfMatch(ifMatch);
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<BankLimitChangeDto> res = idempotent.execute(caller.tenantId(), "approveBankLimit", key,
            "approveBankLimit|" + changeId + "|" + expected, 200, BankLimitChangeDto.class,
            () -> BankLimitChangeDto.of(caps.approve(new Approve(caller.tenantId(), changeId, expected, actor,
                Correlation.current()))));
        return answer(res);
    }

    @PostMapping("/bank-limit-changes/{changeId}:reject")
    @PreAuthorize(DECIDE_AUTH)
    ResponseEntity<BankLimitChangeDto> reject(
        @PathVariable String changeId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody RejectBankLimitChangeRequest b
    ) {
        long expected = parseIfMatch(ifMatch);
        if (b == null || isBlank(b.reason())) {
            throw ProblemException.validation("reason", "reason is required");
        }
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<BankLimitChangeDto> res = idempotent.execute(caller.tenantId(), "rejectBankLimit", key,
            "rejectBankLimit|" + changeId + "|" + expected + "|" + b.reason().trim(), 200, BankLimitChangeDto.class,
            () -> BankLimitChangeDto.of(caps.reject(new Reject(caller.tenantId(), changeId, expected, b.reason(), actor,
                Correlation.current()))));
        return answer(res);
    }

    @GetMapping("/bank-limit-caps")
    @PreAuthorize(READ_AUTH)
    BankLimitCapListDto listCaps() {
        return new BankLimitCapListDto(caps.caps(Caller.current().tenantId()).stream().map(BankLimitCapDto::of).toList());
    }

    private static Money money(MoneyDto m, String field) {
        if (m == null || m.currency() == null || m.amountMinor() <= 0) {
            throw ProblemException.validation(field, field + " must be a positive amount with a currency");
        }
        return Money.ofMinor(m.currency(), m.amountMinor());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static long parseIfMatch(String header) {
        if (header == null || header.isBlank()) {
            throw new ProblemException(428, "PRECONDITION_REQUIRED", "Precondition required",
                "If-Match header carrying the current resource ETag version is required.");
        }
        String n = header.trim();
        if (n.startsWith("W/")) {
            n = n.substring(2).trim();
        }
        if (n.length() >= 2 && n.startsWith("\"") && n.endsWith("\"")) {
            n = n.substring(1, n.length() - 1);
        }
        try {
            return Long.parseLong(n);
        } catch (NumberFormatException e) {
            throw ProblemException.validation("If-Match", "must carry an integer version ETag");
        }
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    private static String actorOf(Caller caller) {
        return caller.subject() != null && !caller.subject().isBlank() ? caller.subject() : "operator";
    }

    private static ResponseEntity<BankLimitChangeDto> answer(Result<BankLimitChangeDto> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status()).eTag(etag(result.body().version()));
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
