package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.paymentsbff.application.port.in.MoneyLocksUseCase;
import com.horus.bap.paymentsbff.application.port.out.MoneyLocksGateway.Locked;
import com.horus.bap.paymentsbff.domain.model.MoneyLock;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import java.net.URI;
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
 * Money Lock (screens 29 to 36). The tenant and customer are the session's; no body or path names one. Locking is instant and needs no
 * step-up; unlocking needs one; keeping the money locked needs none. Every figure and instant is payments' own.
 */
@RestController
@RequestMapping("/v1/payments/money-locks")
class MoneyLocksController {

    private static final Pattern LOCK_ID = Pattern.compile("^lck_[0-9A-Za-z_-]{20,64}$");

    private final MoneyLocksUseCase locks;

    MoneyLocksController(MoneyLocksUseCase locks) {
        this.locks = locks;
    }

    record LockRequest(String accountId, MoneyDto amount) {
    }

    record UnlockRequest(String stepUpToken) {
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record LockDto(String lockId, String accountId, MoneyDto amount, String status, Instant lockedAt, Instant unlockRequestedAt,
                   Instant unlockAt, MoneyDto balance, MoneyDto availableBalance) {
        static LockDto of(MoneyLock l) {
            return new LockDto(l.lockId(), l.accountId(), money(l.amount()), l.status(), l.lockedAt(), l.unlockRequestedAt(), l.unlockAt(),
                    money(l.balance()), money(l.availableBalance()));
        }

        private static MoneyDto money(Money m) {
            return m == null ? null : MoneyDto.of(m);
        }
    }

    record LockList(List<LockDto> locks) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LockDto> lock(@RequestHeader("Idempotency-Key") String key, @RequestBody LockRequest b) {
        if (b == null || b.accountId() == null || b.accountId().isBlank() || b.amount() == null || b.amount().currency() == null
                || !b.amount().currency().matches("[A-Z]{3}") || b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("body", "accountId and a positive amount are required");
        }
        Caller caller = Caller.current();
        Locked done = locks.lock(caller.tenantId(), caller.requireCustomer(), key, b.accountId(),
                Money.ofMinor(b.amount().currency(), b.amount().amountMinor()));
        LockDto body = LockDto.of(done.lock());
        if (done.replayed()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(body);
        }
        return ResponseEntity.created(URI.create("/v1/payments/money-locks/" + body.lockId())).body(body);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<LockList> list() {
        Caller caller = Caller.current();
        LockList body = new LockList(locks.list(caller.tenantId(), caller.requireCustomer()).stream().map(LockDto::of).toList());
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(body);
    }

    @PostMapping("/{lockId}:request-unlock")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LockDto> requestUnlock(@RequestHeader("Idempotency-Key") String key, @PathVariable String lockId,
                                          @RequestBody(required = false) UnlockRequest b) {
        checkLockId(lockId);
        Caller caller = Caller.current();
        Locked done = locks.requestUnlock(caller.tenantId(), caller.requireCustomer(), key, lockId, b == null ? null : b.stepUpToken());
        return answer(done);
    }

    @PostMapping("/{lockId}:cancel-unlock")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<LockDto> cancelUnlock(@RequestHeader("Idempotency-Key") String key, @PathVariable String lockId) {
        checkLockId(lockId);
        Caller caller = Caller.current();
        return answer(locks.cancelUnlock(caller.tenantId(), caller.requireCustomer(), key, lockId));
    }

    private static ResponseEntity<LockDto> answer(Locked done) {
        ResponseEntity.BodyBuilder out = ResponseEntity.ok();
        if (done.replayed()) {
            out.header("Idempotency-Replayed", "true");
        }
        return out.body(LockDto.of(done.lock()));
    }

    /** A malformed id cannot be one of the customer's: the same 404 as an unknown or another customer's lock. */
    private static void checkLockId(String lockId) {
        if (!LOCK_ID.matcher(lockId).matches()) {
            throw new com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused(404, "MONEY_LOCK_NOT_FOUND",
                    RefusalWording.contractWording("MONEY_LOCK_NOT_FOUND").orElseThrow());
        }
    }
}
