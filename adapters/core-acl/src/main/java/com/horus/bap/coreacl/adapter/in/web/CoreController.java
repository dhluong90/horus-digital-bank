package com.horus.bap.coreacl.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.coreacl.application.port.in.CoreUseCase;
import com.horus.bap.coreacl.application.port.in.CoreUseCase.HoldAnswer;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import com.horus.bap.coreacl.domain.model.Hold;
import com.horus.bap.coreacl.domain.model.PlaceHold;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** {@code /core/v1}, called by {@code payments} only (D-080). The tenant comes from the token (AP-17). */
@RestController
class CoreController {

    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");

    private final CoreUseCase core;

    CoreController(CoreUseCase core) {
        this.core = core;
    }

    record MoneyDto(String currency, Long amountMinor) {
        static MoneyDto of(Money m) {
            return m == null ? null : new MoneyDto(m.currency().getCurrencyCode(), m.minorUnits());
        }
    }

    record CoreAccountDto(String accountId, String customerId, String productCode, String currency, String status,
                          List<String> restrictions, MoneyDto balance, MoneyDto availableBalance, LocalDate businessDate,
                          String holderName) {
        static CoreAccountDto of(CoreAccount a) {
            return new CoreAccountDto(a.accountId(), a.customerId(), a.productCode(), a.currency(), a.status(), a.restrictions(),
                    MoneyDto.of(a.balance()),
                    MoneyDto.of(a.availableBalance()), a.businessDate(), a.holderName());
        }
    }

    record CoreHoldRequestDto(String accountId, MoneyDto amount, String reference, String purpose, Instant expiresAt) {
    }

    record CoreHoldDto(String holdId, String accountId, MoneyDto amount, String reference, String requestKey, String status,
                       Instant placedAt, Instant expiresAt, Instant releasedAt) {
        static CoreHoldDto of(Hold h) {
            return new CoreHoldDto(h.holdId(), h.accountId(), MoneyDto.of(h.amount()), h.reference(), h.requestKey(),
                    h.status().name(), h.placedAt(), h.expiresAt(), h.releasedAt());
        }
    }

    record CoreHoldListDto(List<CoreHoldDto> data) {
    }

    @GetMapping("/core/v1/accounts/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreAccountDto account(@PathVariable String accountId) {
        return CoreAccountDto.of(core.account(Caller.current().tenantId(), accountId));
    }

    @PostMapping("/core/v1/holds")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.write')")
    ResponseEntity<CoreHoldDto> place(@RequestHeader("Idempotency-Key") String key, @RequestBody CoreHoldRequestDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.accountId() == null || body.accountId().isBlank() || body.accountId().length() > 34) {
            v.add(new ProblemBody.Violation("accountId", "INVALID", "is required, at most 34 characters"));
        }
        if (body == null || body.amount() == null || body.amount().currency() == null || !CURRENCY.matcher(body.amount().currency()).matches()
                || body.amount().amountMinor() == null || body.amount().amountMinor() < 0) {
            v.add(new ProblemBody.Violation("amount", "INVALID", "currency is ISO 4217 and amountMinor is not negative"));
        }
        if (body == null || body.reference() == null || body.reference().isBlank() || body.reference().length() > 64) {
            v.add(new ProblemBody.Violation("reference", "INVALID", "is required, at most 64 characters"));
        }
        if (body != null && body.purpose() != null && !"PAYMENT".equals(body.purpose())) {
            v.add(new ProblemBody.Violation("purpose", "INVALID", "must be PAYMENT"));
        }
        if (key.length() > 128) {
            v.add(new ProblemBody.Violation("Idempotency-Key", "INVALID", "at most 128 characters"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "The request does not match the contract.", v);
        }
        PlaceHold request = new PlaceHold(body.accountId(), Money.ofMinor(body.amount().currency(), body.amount().amountMinor()),
                body.reference(), "PAYMENT", body.expiresAt());
        HoldAnswer answer = core.place(Caller.current().tenantId(), key, request);
        return ResponseEntity.status(answer.status())
                .header("Idempotency-Replayed", String.valueOf(answer.replayed()))
                .body(CoreHoldDto.of(answer.hold()));
    }

    @GetMapping("/core/v1/holds")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.read')")
    CoreHoldListDto find(@RequestParam String reference, @RequestParam(defaultValue = "20") int limit) {
        if (reference.isBlank() || reference.length() > 64 || limit < 1 || limit > 20) {
            throw new ProblemException(422, "VALIDATION_FAILED", "Validation failed", "reference is 1 to 64 characters; limit is 1 to 20.");
        }
        return new CoreHoldListDto(core.findHolds(Caller.current().tenantId(), reference, limit).stream().map(CoreHoldDto::of).toList());
    }

    @PostMapping("/core/v1/holds/{holdId}:release")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.write')")
    ResponseEntity<CoreHoldDto> release(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key) {
        HoldAnswer answer = core.release(Caller.current().tenantId(), key, holdId);
        return ResponseEntity.ok().header("Idempotency-Replayed", String.valueOf(answer.replayed())).body(CoreHoldDto.of(answer.hold()));
    }
}
