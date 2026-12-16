package com.horus.bap.payments.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.CustomerLimitUseCase;
import com.horus.bap.payments.domain.model.CustomerLimit;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * The customer's own lower limits (#300, D-104). Called by {@code payments-bff} with its service token for the customer in
 * {@code X-Customer-Id}; the customer is never in a body. iam is called outside any transaction by the service; an answer is stored
 * for replay only after the effect committed, and the step-up token is never stored (the fingerprint holds a hash of it).
 */
@RestController
@RequestMapping("/api/v1/customer-limits")
class CustomerLimitController {

    private static final String WRITE = "hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')";
    private static final String READ = "hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')";
    private static final int MAX_TOKEN = 100;
    private static final int MAX_TYPE = 40;

    private final CustomerLimitUseCase limits;
    private final Idempotency idempotency;
    private final ObjectMapper json;

    CustomerLimitController(CustomerLimitUseCase limits, Idempotency idempotency, ObjectMapper json) {
        this.limits = limits;
        this.idempotency = idempotency;
        this.json = json;
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record SetRequest(MoneyDto limit, String stepUpToken) {
    }

    /** One limit. {@code bankMaximum} and {@code used} come with the list only. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record LimitDto(String limitType, String currency, MoneyDto bankMaximum, MoneyDto limit, MoneyDto used, MoneyDto pendingLimit,
                    Instant pendingRequestedAt, Instant pendingEffectiveAt) {
        static LimitDto of(CustomerLimit l) {
            return new LimitDto(l.limitType(), l.daily().currency().getCurrencyCode(), null, MoneyDto.of(l.effective()), null,
                    l.waiting() ? MoneyDto.of(l.pending()) : null, l.waiting() ? l.pendingRequestedAt() : null,
                    l.waiting() ? l.pendingEffectiveAt() : null);
        }

        static LimitDto of(CustomerLimitUseCase.View v) {
            CustomerLimit w = v.waiting();
            return new LimitDto(v.limitType(), v.currency(), MoneyDto.of(v.bankMaximum()), MoneyDto.of(v.limit()), MoneyDto.of(v.used()),
                    w == null ? null : MoneyDto.of(w.pending()), w == null ? null : w.pendingRequestedAt(),
                    w == null ? null : w.pendingEffectiveAt());
        }
    }

    record LimitList(List<LimitDto> limits) {
    }

    @GetMapping
    @PreAuthorize(READ)
    LimitList list() {
        Caller caller = Caller.current();
        return new LimitList(limits.list(caller.tenantId(), caller.requireCustomer()).stream().map(LimitDto::of).toList());
    }

    @PostMapping("/{limitType}:set")
    @PreAuthorize(WRITE)
    ResponseEntity<LimitDto> set(@PathVariable String limitType, @RequestHeader("Idempotency-Key") String key, @RequestBody SetRequest b) {
        checkType(limitType);
        if (b == null || b.limit() == null || b.limit().currency() == null || b.limit().amountMinor() <= 0) {
            throw ProblemException.validation("limit", "a limit of more than zero with a currency is required");
        }
        if (b.stepUpToken() != null && b.stepUpToken().length() > MAX_TOKEN) {
            throw ProblemException.validation("stepUpToken", "must be at most " + MAX_TOKEN + " characters");
        }
        Money requested;
        try {
            requested = Money.ofMinor(b.limit().currency(), b.limit().amountMinor());
        } catch (RuntimeException e) {
            throw ProblemException.validation("limit.currency", "must be an ISO 4217 code");
        }
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        String token = b.stepUpToken() == null || b.stepUpToken().isBlank() ? null : b.stepUpToken();
        // The token is not stored: the fingerprint holds only a SHA-256 of it.
        Idempotency.Claim claim = idempotency.claim(tenant, "setCustomerLimit", key, Idempotency.hash(String.join("|", "setCustomerLimit",
                customer, limitType, b.limit().currency(), Long.toString(b.limit().amountMinor()), token == null ? "" : Idempotency.hash(token))));
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), LimitDto.class));
        }
        LimitDto body = run(tenant, "setCustomerLimit", key,
                () -> LimitDto.of(limits.set(tenant, customer, key, limitType, requested, token, Correlation.current())));
        idempotency.complete(tenant, "setCustomerLimit", key, 200, json.writeValueAsString(body));
        return ResponseEntity.ok(body);
    }

    @PostMapping("/{limitType}:cancel-raise")
    @PreAuthorize(WRITE)
    ResponseEntity<LimitDto> cancelRaise(@PathVariable String limitType, @RequestHeader("Idempotency-Key") String key) {
        checkType(limitType);
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        Idempotency.Claim claim = idempotency.claim(tenant, "cancelCustomerLimitRaise", key,
                Idempotency.hash(String.join("|", "cancelCustomerLimitRaise", customer, limitType)));
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), LimitDto.class));
        }
        LimitDto body = run(tenant, "cancelCustomerLimitRaise", key,
                () -> LimitDto.of(limits.cancelRaise(tenant, customer, limitType, Correlation.current())));
        idempotency.complete(tenant, "cancelCustomerLimitRaise", key, 200, json.writeValueAsString(body));
        return ResponseEntity.ok(body);
    }

    private static void checkType(String limitType) {
        if (limitType == null || limitType.isBlank() || limitType.length() > MAX_TYPE) {
            throw ProblemException.notFound("LIMIT_TYPE_UNKNOWN", "There is no limit for this type of payment.");
        }
    }

    private <T> T run(String tenant, String operation, String key, Supplier<T> work) {
        try {
            return work.get();
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, operation, key);
            throw e;
        }
    }
}
