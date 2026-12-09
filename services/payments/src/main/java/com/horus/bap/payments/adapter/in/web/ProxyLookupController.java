package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.CreateProxyLookupRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.ProxyLookupDto;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Create;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Proxy lookup record storage and single-use confirmation (W12). */
@RestController
@RequestMapping("/api/v1/proxy-lookups")
class ProxyLookupController {

    /** Contract cap on a lookup's validity; the default validity comes from {@code payments.proxy-lookup.validity}. */
    private static final long MAX_TTL_SECONDS = 86_400L;
    /** Record mode stores caller-asserted payee data, so it needs its own scope (contract scope payments:proxy-record, issue #290). */
    static final String RECORD_MODE_AUTHORITY = "SCOPE_svc:payments.proxy-record";

    private final ProxyLookupUseCase lookups;
    private final IdempotentExecutor idempotent;
    private final Clock clock;

    ProxyLookupController(ProxyLookupUseCase lookups, IdempotentExecutor idempotent, Clock clock) {
        this.lookups = lookups;
        this.idempotent = idempotent;
        this.clock = clock;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<ProxyLookupDto> create(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody CreateProxyLookupRequest b
    ) {
        if (b == null || isBlank(b.proxyType()) || isBlank(b.proxyValue())) {
            throw ProblemException.validation("body", "proxyType and proxyValue are required");
        }
        requireRecordModeScope();
        Expiry expiry = resolveExpiry(b);
        Caller caller = Caller.current();
        if (!isBlank(b.partyId())) {
            // Counted before the idempotent effect and committed on its own, so a failed lookup still costs a unit (#364).
            lookups.spendLookupBudget(caller.tenantId(), b.partyId());
        }
        boolean onUs = Boolean.TRUE.equals(b.onUs());
        String fingerprint = String.join("|",
            "createProxyLookup",
            String.valueOf(b.lookupId()),
            String.valueOf(b.partyId()),
            b.proxyType().trim(),
            b.proxyValue().trim(),
            String.valueOf(b.bankCode()),
            String.valueOf(b.accountNumber()),
            String.valueOf(b.payeeNameMasked()),
            String.valueOf(onUs),
            expiry.fingerprintToken()
        );
        Result<ProxyLookupDto> result = idempotent.execute(
            caller.tenantId(), "createProxyLookup", key, fingerprint, 201, ProxyLookupDto.class,
            () -> ProxyLookupDto.of(lookups.create(new Create(
                caller.tenantId(),
                b.lookupId(),
                b.partyId(),
                null,
                b.proxyType(),
                b.proxyValue(),
                b.bankCode(),
                b.accountNumber(),
                b.payeeNameMasked(),
                onUs,
                expiry.expiresAt()
            )))
        );
        return answer(result);
    }

    @GetMapping("/{lookupId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    ProxyLookupDto get(@PathVariable String lookupId) {
        return ProxyLookupDto.of(lookups.get(Caller.current().tenantId(), lookupId));
    }

    @PostMapping("/{lookupId}:confirm")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<ProxyLookupDto> confirm(
        @PathVariable String lookupId,
        @RequestHeader("Idempotency-Key") String key
    ) {
        Caller caller = Caller.current();
        Result<ProxyLookupDto> result = idempotent.execute(
            caller.tenantId(), "confirmProxyLookup", key, "confirm|" + lookupId, 200, ProxyLookupDto.class,
            () -> ProxyLookupDto.of(lookups.confirm(caller.tenantId(), lookupId))
        );
        return answer(result);
    }

    private Expiry resolveExpiry(CreateProxyLookupRequest b) {
        if (b.expiresAt() != null) {
            Instant now = clock.instant();
            if (!b.expiresAt().isAfter(now) || b.expiresAt().isAfter(now.plusSeconds(MAX_TTL_SECONDS))) {
                throw ProblemException.validation("expiresAt", "must be in the future and at most " + MAX_TTL_SECONDS + " seconds ahead");
            }
            return new Expiry(b.expiresAt(), b.expiresAt().toString());
        }
        if (b.ttlSeconds() == null) {
            return new Expiry(lookups.defaultExpiry(), "ttl:default");
        }
        long ttl = b.ttlSeconds();
        if (ttl < 1 || ttl > MAX_TTL_SECONDS) {
            throw ProblemException.validation("ttlSeconds", "must be between 1 and " + MAX_TTL_SECONDS);
        }
        return new Expiry(clock.instant().plusSeconds(ttl), "ttl:" + ttl);
    }

    private static void requireRecordModeScope() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean granted = auth != null && auth.getAuthorities().stream()
            .anyMatch(a -> RECORD_MODE_AUTHORITY.equals(a.getAuthority()));
        if (!granted) {
            throw new AccessDeniedException("record mode needs " + RECORD_MODE_AUTHORITY);
        }
    }

    private record Expiry(Instant expiresAt, String fingerprintToken) {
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
