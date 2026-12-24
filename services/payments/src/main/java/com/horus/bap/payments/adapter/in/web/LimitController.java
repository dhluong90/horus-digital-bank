package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.LimitCounterDto;
import com.horus.bap.payments.adapter.in.web.Dtos.LimitReservationDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ReleaseLimitByKeyRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.ReleaseLimitDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ReserveLimitRequest;
import com.horus.bap.payments.application.port.in.LimitUseCase;
import com.horus.bap.payments.application.port.in.LimitUseCase.ReleaseById;
import com.horus.bap.payments.application.port.in.LimitUseCase.ReleaseByKey;
import com.horus.bap.payments.application.port.in.LimitUseCase.Reserve;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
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

/** Atomic daily limit counter reservations and release by key (W22). */
@RestController
@RequestMapping("/api/v1")
class LimitController {

    private static final long DEFAULT_TTL_SECONDS = 1_800L;
    private static final long MAX_TTL_SECONDS = 604_800L;

    private final LimitUseCase limits;
    private final IdempotentExecutor idempotent;
    private final Clock clock;

    LimitController(LimitUseCase limits, IdempotentExecutor idempotent, Clock clock) {
        this.limits = limits;
        this.idempotent = idempotent;
        this.clock = clock;
    }

    @PostMapping("/limit-reservations")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<LimitReservationDto> reserve(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody ReserveLimitRequest b
    ) {
        if (b == null || isBlank(b.partyId()) || isBlank(b.limitType()) || b.amount() == null || b.limit() == null) {
            throw ProblemException.validation("body", "partyId, limitType, amount and limit are required");
        }
        if (b.amount().amountMinor() <= 0 || b.limit().amountMinor() <= 0) {
            throw ProblemException.validation("amount.amountMinor", "amount and limit must be greater than zero");
        }
        Instant expiresAt = resolveExpiresAt(b);
        String reservationKey = isBlank(b.reservationKey()) ? key : b.reservationKey().trim();
        Caller caller = Caller.current();
        String fingerprint = String.join("|", "reserveLimit", b.partyId(), b.limitType(), reservationKey,
            b.amount().currency(), String.valueOf(b.amount().amountMinor()),
            b.limit().currency(), String.valueOf(b.limit().amountMinor()),
            String.valueOf(b.businessDate()), expiresAt.toString(), String.valueOf(b.channel()));
        Result<LimitReservationDto> res = idempotent.execute(
            caller.tenantId(), "reserveLimit", key, fingerprint, 201, LimitReservationDto.class,
            () -> LimitReservationDto.of(limits.reserve(new Reserve(
                caller.tenantId(), reservationKey, b.paymentId(), b.partyId(), b.limitType(), b.businessDate(),
                Money.ofMinor(b.amount().currency(), b.amount().amountMinor()),
                Money.ofMinor(b.limit().currency(), b.limit().amountMinor()),
                expiresAt, Correlation.current(), isBlank(b.channel()) ? null : b.channel().trim()))));
        return answer(res);
    }

    @GetMapping("/limit-reservations/{reservationId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    LimitReservationDto getReservation(@PathVariable String reservationId) {
        return LimitReservationDto.of(limits.getReservation(Caller.current().tenantId(), reservationId));
    }

    @PostMapping("/limit-reservations/{reservationId}:release")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<ReleaseLimitDto> releaseById(
        @PathVariable String reservationId,
        @RequestHeader("Idempotency-Key") String key
    ) {
        Caller caller = Caller.current();
        Result<ReleaseLimitDto> res = idempotent.execute(
            caller.tenantId(), "releaseLimitById", key, "releaseById|" + reservationId,
            200, ReleaseLimitDto.class,
            () -> ReleaseLimitDto.of(limits.releaseById(
                new ReleaseById(caller.tenantId(), reservationId, Correlation.current()))));
        return answer(res);
    }

    @PostMapping("/limit-reservations:release-by-key")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<ReleaseLimitDto> releaseByKey(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody ReleaseLimitByKeyRequest b
    ) {
        if (b == null || isBlank(b.reservationKey())) {
            throw ProblemException.validation("reservationKey", "reservationKey is required");
        }
        Caller caller = Caller.current();
        Result<ReleaseLimitDto> res = idempotent.execute(
            caller.tenantId(), "releaseLimitByKey", key, "releaseByKey|" + b.reservationKey().trim(),
            200, ReleaseLimitDto.class,
            () -> ReleaseLimitDto.of(limits.releaseByKey(
                new ReleaseByKey(caller.tenantId(), b.reservationKey().trim(), Correlation.current()))));
        return answer(res);
    }

    @GetMapping("/limit-counters")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    LimitCounterDto getCounter(
        @RequestParam String partyId,
        @RequestParam String limitType,
        @RequestParam(defaultValue = "SGD") String currency,
        @RequestParam(required = false) LocalDate businessDate,
        @RequestParam(required = false) String channel
    ) {
        String tenantId = Caller.current().tenantId();
        return LimitCounterDto.of(limits.getCounter(tenantId, partyId, limitType, businessDate, currency),
            limits.getAppliedLimits(tenantId, partyId, limitType, channel, currency));
    }

    private Instant resolveExpiresAt(ReserveLimitRequest b) {
        if (b.expiresAt() != null) {
            return b.expiresAt();
        }
        long ttl = b.ttlSeconds() != null ? b.ttlSeconds() : DEFAULT_TTL_SECONDS;
        if (ttl <= 0 || ttl > MAX_TTL_SECONDS) {
            throw ProblemException.validation("ttlSeconds", "must be between 1 and " + MAX_TTL_SECONDS);
        }
        return clock.instant().plusSeconds(ttl);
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
