package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.MoneyLockUseCase;
import com.horus.bap.payments.domain.model.MoneyLock;
import java.net.URI;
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
 * Money Lock (#306, D-102). Called by {@code payments-bff} with its service token for the customer in {@code X-Customer-Id}; the
 * customer is never in a body, and another customer's lock id answers the same 404 as an unknown one. The core and iam are called
 * outside any transaction by the service; an answer is stored for replay only after the effect committed.
 */
@RestController
@RequestMapping("/api/v1/money-locks")
class MoneyLockController {

    private static final String WRITE = "hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')";
    private static final String READ = "hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')";
    private static final int MAX_TOKEN = 100;

    private final MoneyLockUseCase locks;
    private final Idempotency idempotency;
    private final ObjectMapper json;

    MoneyLockController(MoneyLockUseCase locks, Idempotency idempotency, ObjectMapper json) {
        this.locks = locks;
        this.idempotency = idempotency;
        this.json = json;
    }

    record MoneyDto(String currency, long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record LockRequest(String accountId, MoneyDto amount) {
    }

    record UnlockRequest(String stepUpToken) {
    }

    record LockDto(String lockId, String accountId, MoneyDto amount, String status, Instant lockedAt, Instant unlockRequestedAt,
                   Instant unlockAt, MoneyDto balance, MoneyDto availableBalance) {
        static LockDto of(MoneyLock l) {
            return of(l, null, null);
        }

        static LockDto of(MoneyLock l, Money balance, Money available) {
            return new LockDto(l.lockId(), l.accountId(), MoneyDto.of(l.amount()), l.status().name(), l.lockedAt(),
                    l.unlockRequestedAt(), l.unlockAt(), MoneyDto.of(balance), MoneyDto.of(available));
        }
    }

    record LockList(List<LockDto> locks) {
    }

    record AvailabilityDto(String accountId, MoneyDto balance, MoneyDto availableBalance) {
    }

    record PolicyDto(long unlockWaitHours) {
    }

    @PostMapping
    @PreAuthorize(WRITE)
    ResponseEntity<LockDto> lock(@RequestHeader("Idempotency-Key") String key, @RequestBody LockRequest b) {
        if (b == null || b.accountId() == null || b.accountId().isBlank() || b.amount() == null || b.amount().currency() == null
                || b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("body", "accountId and an amount of more than zero are required");
        }
        Money amount;
        try {
            amount = Money.ofMinor(b.amount().currency(), b.amount().amountMinor());
        } catch (RuntimeException e) {
            throw ProblemException.validation("amount.currency", "must be an ISO 4217 code");
        }
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        String fingerprint = Idempotency.hash(String.join("|", "lockFunds", customer, b.accountId().trim(),
                b.amount().currency(), Long.toString(b.amount().amountMinor())));
        Idempotency.Claim claim = idempotency.claim(tenant, "lockFunds", key, fingerprint);
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), LockDto.class));
        }
        LockDto body = run(tenant, "lockFunds", key,
                () -> LockDto.of(locks.lock(tenant, customer, key, b.accountId().trim(), amount, Correlation.current())));
        idempotency.complete(tenant, "lockFunds", key, 201, json.writeValueAsString(body));
        return ResponseEntity.created(URI.create("/api/v1/money-locks/" + body.lockId())).body(body);
    }

    @GetMapping
    @PreAuthorize(READ)
    LockList list() {
        Caller caller = Caller.current();
        return new LockList(locks.list(caller.tenantId(), caller.requireCustomer(), Correlation.current()).stream()
                .map(v -> LockDto.of(v.lock(), v.balance(), v.available())).toList());
    }

    @GetMapping("/availability")
    @PreAuthorize(READ)
    AvailabilityDto availability(@org.springframework.web.bind.annotation.RequestParam String accountId) {
        Caller caller = Caller.current();
        MoneyLockUseCase.Availability a = locks.availability(caller.tenantId(), caller.requireCustomer(), accountId);
        return new AvailabilityDto(a.accountId(), MoneyDto.of(a.balance()), MoneyDto.of(a.available()));
    }

    @GetMapping("/policy")
    @PreAuthorize(READ)
    PolicyDto policy() {
        Caller.current().requireCustomer();
        return new PolicyDto(locks.unlockWait().toHours());
    }

    @GetMapping("/{lockId}")
    @PreAuthorize(READ)
    LockDto read(@PathVariable String lockId) {
        Caller caller = Caller.current();
        return LockDto.of(locks.read(caller.tenantId(), caller.requireCustomer(), lockId));
    }

    @PostMapping("/{lockId}:request-unlock")
    @PreAuthorize(WRITE)
    ResponseEntity<LockDto> requestUnlock(@PathVariable String lockId, @RequestHeader("Idempotency-Key") String key,
                                          @RequestBody UnlockRequest b) {
        if (b == null || b.stepUpToken() == null || b.stepUpToken().isBlank()) {
            throw ProblemException.validation("stepUpToken", "is required");
        }
        if (b.stepUpToken().length() > MAX_TOKEN) {
            throw ProblemException.validation("stepUpToken", "must be at most " + MAX_TOKEN + " characters");
        }
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        // The token is not stored: the fingerprint holds only a SHA-256 of it.
        Idempotency.Claim claim = idempotency.claim(tenant, "requestMoneyLockUnlock", key,
                Idempotency.hash(String.join("|", "requestMoneyLockUnlock", customer, lockId, Idempotency.hash(b.stepUpToken()))));
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), LockDto.class));
        }
        LockDto body = run(tenant, "requestMoneyLockUnlock", key,
                () -> LockDto.of(locks.requestUnlock(tenant, customer, key, lockId, b.stepUpToken(), Correlation.current())));
        idempotency.complete(tenant, "requestMoneyLockUnlock", key, 200, json.writeValueAsString(body));
        return ResponseEntity.ok(body);
    }

    @PostMapping("/{lockId}:cancel-unlock")
    @PreAuthorize(WRITE)
    ResponseEntity<LockDto> cancelUnlock(@PathVariable String lockId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        Idempotency.Claim claim = idempotency.claim(tenant, "cancelMoneyLockUnlock", key,
                Idempotency.hash(String.join("|", "cancelMoneyLockUnlock", customer, lockId)));
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), LockDto.class));
        }
        LockDto body = run(tenant, "cancelMoneyLockUnlock", key,
                () -> LockDto.of(locks.cancelUnlock(tenant, customer, lockId, Correlation.current())));
        idempotency.complete(tenant, "cancelMoneyLockUnlock", key, 200, json.writeValueAsString(body));
        return ResponseEntity.ok(body);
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
