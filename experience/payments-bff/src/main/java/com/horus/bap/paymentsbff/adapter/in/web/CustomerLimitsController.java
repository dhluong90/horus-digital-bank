package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.paymentsbff.application.port.in.CustomerLimitsUseCase;
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway.Changed;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.config.MethodsProperties;
import com.horus.bap.paymentsbff.domain.model.CustomerLimit;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * My limits (screens 04 to 10). The tenant and customer are the session's; no body or path names one. Lowering is instant and needs no
 * step-up; raising needs one and waits, and payments decides which a request is. Every figure and instant is payments' own.
 */
@RestController
@RequestMapping("/v1/payments/limits")
class CustomerLimitsController {

    private static final Pattern LIMIT_TYPE = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");
    private static final int MAX_TOKEN = 100;

    private final CustomerLimitsUseCase limits;

    private final MethodsProperties methods;

    CustomerLimitsController(CustomerLimitsUseCase limits, MethodsProperties methods) {
        this.limits = limits;
        this.methods = methods;
    }

    record SetRequest(MoneyDto limit, String stepUpToken) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record LimitDto(String limitType, String displayName, String currency, MoneyDto bankMaximum, MoneyDto limit, MoneyDto used, MoneyDto pendingLimit,
                    Instant pendingRequestedAt, Instant pendingEffectiveAt) {
        /** @param displayName the bank's name of a type it added by configuration; null for a type the app has words for (#682) */
        static LimitDto of(CustomerLimit l, String displayName) {
            return new LimitDto(l.limitType(), displayName, l.currency(), money(l.bankMaximum()), money(l.limit()), money(l.used()),
                    money(l.pendingLimit()), l.pendingRequestedAt(), l.pendingEffectiveAt());
        }

        private static MoneyDto money(Money m) {
            return m == null ? null : MoneyDto.of(m);
        }
    }

    record LimitList(List<LimitDto> limits) {
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<LimitList> list() {
        Caller caller = Caller.current();
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(new LimitList(limits.list(caller.tenantId(), caller.requireCustomer()).stream().map(this::dto).toList()));
    }

    @PostMapping("/{limitType}:set")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LimitDto> set(@RequestHeader("Idempotency-Key") String key, @PathVariable String limitType,
                                 @RequestBody SetRequest b) {
        checkType(limitType);
        if (b == null || b.limit() == null || b.limit().currency() == null || !b.limit().currency().matches("[A-Z]{3}")
                || b.limit().amountMinor() <= 0) {
            throw ProblemException.validation("limit", "a limit of more than zero with a currency is required");
        }
        if (b.stepUpToken() != null && b.stepUpToken().length() > MAX_TOKEN) {
            throw ProblemException.validation("stepUpToken", "must be at most " + MAX_TOKEN + " characters");
        }
        Caller caller = Caller.current();
        Changed done = limits.set(caller.tenantId(), caller.requireCustomer(), key, limitType,
                Money.ofMinor(b.limit().currency(), b.limit().amountMinor()), b.stepUpToken());
        return answer(done);
    }

    @PostMapping("/{limitType}:cancel-raise")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LimitDto> cancelRaise(@RequestHeader("Idempotency-Key") String key, @PathVariable String limitType) {
        checkType(limitType);
        Caller caller = Caller.current();
        return answer(limits.cancelRaise(caller.tenantId(), caller.requireCustomer(), key, limitType));
    }

    private LimitDto dto(CustomerLimit l) {
        return LimitDto.of(l, methods.nameOfPaymentType(l.limitType()));
    }

    private ResponseEntity<LimitDto> answer(Changed done) {
        ResponseEntity.BodyBuilder out = ResponseEntity.ok().header("Cache-Control", "no-store");
        if (done.replayed()) {
            out.header("Idempotency-Replayed", "true");
        }
        return out.body(dto(done.limit()));
    }

    /** A malformed type cannot be one we offer: the same 404 as an unknown one. */
    private static void checkType(String limitType) {
        if (!LIMIT_TYPE.matcher(limitType).matches()) {
            throw new PaymentProcess.Refused(404, "LIMIT_TYPE_UNKNOWN", RefusalWording.contractWording("LIMIT_TYPE_UNKNOWN").orElseThrow());
        }
    }
}
