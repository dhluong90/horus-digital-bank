package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.CreateProxyLookupRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.ProxyLookupDto;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Create;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.QrResolution;
import com.horus.bap.payments.application.port.in.ProxyLookupUseCase.Resolution;
import com.horus.bap.payments.application.port.out.RegisteredNameReadAudit;
import com.horus.bap.payments.application.service.NameCheckRenewal;
import com.horus.bap.payments.application.service.ProxyLookupNotFound;
import com.horus.bap.payments.application.service.ProxyLookupPolicy;
import com.horus.bap.payments.domain.model.ProxyLookup;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.support.TransactionTemplate;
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
import tools.jackson.databind.ObjectMapper;

/**
 * Proxy lookups (W12): resolve mode through the hub (#292), record mode for an already resolved lookup, and single-use
 * confirmation. In resolve mode the hub call runs outside any transaction; the lookup and its idempotent answer commit together.
 */
@RestController
@RequestMapping("/api/v1/proxy-lookups")
class ProxyLookupController {

    /** Contract cap on a lookup's validity; the default validity comes from {@code payments.proxy-lookup.validity}. */
    private static final long MAX_TTL_SECONDS = 86_400L;
    /** Record mode stores caller-asserted payee data, so it needs its own scope (contract scope payments:proxy-record, issue #290). */
    static final String RECORD_MODE_AUTHORITY = "SCOPE_svc:payments.proxy-record";

    /** Contract bound of {@code value} in resolve mode. */
    private static final int MAX_VALUE_LENGTH = 128;

    private final ProxyLookupUseCase lookups;
    private final IdempotentExecutor idempotent;
    private final Idempotency idempotency;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final Clock clock;
    private final RegisteredNameReadAudit nameReads;
    private final NameCheckRenewal renewal;

    ProxyLookupController(ProxyLookupUseCase lookups, IdempotentExecutor idempotent, Idempotency idempotency,
                          TransactionTemplate tx, ObjectMapper json, Clock clock, RegisteredNameReadAudit nameReads,
                          NameCheckRenewal renewal) {
        this.renewal = renewal;
        this.nameReads = nameReads;
        this.lookups = lookups;
        this.idempotent = idempotent;
        this.idempotency = idempotency;
        this.tx = tx;
        this.json = json;
        this.clock = clock;
    }

    @PostMapping
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')")
    ResponseEntity<ProxyLookupDto> create(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody CreateProxyLookupRequest b
    ) {
        if (b != null && b.resolveMode()) {
            return resolve(key, b);
        }
        if (b == null || isBlank(b.proxyType()) || isBlank(b.proxyValue())) {
            throw ProblemException.validation("body", "proxyType and proxyValue are required");
        }
        requireRecordModeScope();
        Expiry expiry = resolveExpiry(b);
        Caller caller = Caller.current();
        if (!isBlank(b.partyId())) {
            requireNotReserved(b.partyId());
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
                expiry.expiresAt(),
                null
            )))
        );
        return answer(result);
    }

    /**
     * Resolve mode (#292): the budget is spent first and committed on its own, then the hub is asked outside any transaction,
     * and the destination is stored bound to the new opaque {@code lookupId}. A replay answers the stored lookup without asking
     * the hub again. Violations name the field only; none repeats the value.
     */
    private ResponseEntity<ProxyLookupDto> resolve(String key, CreateProxyLookupRequest b) {
        if (b.hasRecordModeFields() || isBlank(b.partyId()) || isBlank(b.method()) || (b.value() == null) == (b.qrPayload() == null)) {
            throw ProblemException.validation("body",
                "resolve mode takes partyId, method and exactly one of value or qrPayload, and no record-mode field");
        }
        if (b.value() != null && (b.value().isBlank() || b.value().length() > MAX_VALUE_LENGTH)) {
            throw ProblemException.validation("value", "must be 1 to " + MAX_VALUE_LENGTH + " characters");
        }
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String partyId = b.partyId().trim();
        requireNotReserved(partyId);
        String method = b.method().trim();
        lookups.spendLookupBudget(tenant, partyId);
        if (b.qrPayload() != null) {
            return resolveQr(key, tenant, partyId, method, b.qrPayload());
        }
        String value = b.value().trim();
        String text = String.join("|", "resolveProxyLookup", partyId, method, value);
        Idempotency.Claim claim = idempotency.claim(tenant, "createProxyLookup", key, Idempotency.hash(text));
        if (claim.replay()) {
            return answer(new Result<>(200, json.readValue(claim.body(), ProxyLookupDto.class), true));
        }
        try {
            Resolution r = lookups.resolve(tenant, method, value);
            ProxyLookupDto body = tx.execute(status -> {
                ProxyLookupDto dto = ProxyLookupDto.of(lookups.create(new Create(tenant, null, partyId, r.method(), r.proxyType(),
                    value, r.bankCode(), null, r.maskedName(), r.onUs(), r.expiresAt(), r.hubLookupId(), null, r.registeredName())));
                idempotency.complete(tenant, "createProxyLookup", key, 201, json.writeValueAsString(dto));
                return dto;
            });
            return answer(new Result<>(201, body, false));
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, "createProxyLookup", key);
            throw e;
        }
    }

    /**
     * Resolve mode from a scanned SGQR (#293). The payload is decoded, bounded and refused before any hub call; the proxy found in it
     * is then resolved exactly as a typed proxy is, so the standard name check and limits apply to the order. The idempotency hash
     * covers the payload, which is never stored or logged. Violations never repeat the payload or any decoded field.
     */
    private ResponseEntity<ProxyLookupDto> resolveQr(String key, String tenant, String partyId, String method, String payload) {
        String text = String.join("|", "resolveQrLookup", partyId, method, payload);
        Idempotency.Claim claim = idempotency.claim(tenant, "createProxyLookup", key, Idempotency.hash(text));
        if (claim.replay()) {
            return answer(new Result<>(200, json.readValue(claim.body(), ProxyLookupDto.class), true));
        }
        try {
            QrResolution q = lookups.resolveQr(tenant, method, payload);
            Resolution r = q.resolution();
            ProxyLookupDto body = tx.execute(status -> {
                ProxyLookupDto dto = ProxyLookupDto.of(lookups.create(new Create(tenant, null, partyId, method, r.proxyType(),
                    q.proxyValue(), r.bankCode(), null, r.maskedName(), r.onUs(), r.expiresAt(), r.hubLookupId(), q.qr(),
                    r.registeredName())));
                idempotency.complete(tenant, "createProxyLookup", key, 201, json.writeValueAsString(dto));
                return dto;
            });
            return answer(new Result<>(201, body, false));
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, "createProxyLookup", key);
            throw e;
        }
    }

    @GetMapping("/{lookupId}")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')")
    ProxyLookupDto get(@PathVariable String lookupId) {
        String tenant = Caller.current().tenantId();
        return ProxyLookupDto.of(lookups.get(tenant, lookupId), bankService() ? renewal.renewable(tenant, lookupId).orElse(null) : null);
    }

    /** A token of a bank service that carries no customer scope; only it learns whether a check can be renewed (#701). */
    private static boolean bankService() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && has(auth, "SCOPE_svc:payments.read") && !has(auth, "SCOPE_svc:payments.customer.read");
    }

    private static boolean has(Authentication auth, String authority) {
        return auth.getAuthorities().stream().anyMatch(a -> authority.equals(a.getAuthority()));
    }

    /**
     * The registered account name the hub returned for a resolved lookup, for the bank's own screening (payment-process). Service
     * scope only: a customer token is refused, so the full name never reaches a channel. The name is not logged.
     */
    @GetMapping("/{lookupId}/registered-name")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.write')")
    ResponseEntity<RegisteredNameDto> registeredName(@PathVariable String lookupId) {
        Caller caller = Caller.current();
        ProxyLookup l;
        try {
            l = lookups.get(caller.tenantId(), lookupId);
        } catch (ProxyLookupNotFound e) {
            nameReads.record(caller.tenantId(), lookupId, caller.subject(), false, clock.instant(), RegisteredNameReadAudit.REGISTERED_NAME); // a probe for an unknown lookup is on the trail too
            throw e;
        }
        nameReads.record(caller.tenantId(), lookupId, caller.subject(), true, clock.instant(), RegisteredNameReadAudit.REGISTERED_NAME); // who, tenant, lookup, time; never the name
        // Never cached by a client or an intermediary: the body is personal data.
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new RegisteredNameDto(l.lookupId(), l.tenantId(), l.partyId(), l.status().name(), l.expiresAt(), l.payeeNameRegistered()));
    }

    /**
     * {@code registeredName} is null when the hub gave none; the screening then fails closed. {@code tenantId}, {@code partyId},
     * {@code status} and {@code expiresAt} let the screening check that the lookup is the order's own, confirmed and unexpired.
     */
    record RegisteredNameDto(String lookupId, String tenantId, String partyId, String status, Instant expiresAt, String registeredName) {
        @Override
        public String toString() {
            return "RegisteredNameDto[lookupId=" + lookupId + "]";
        }
    }

    /**
     * The payee of a lookup as the customer gave it, for the bank's fraud assessment (payment-process, #717): the proxy kind
     * (MOBILE, NRIC or UEN) and its value in full. Service scope only, never cached, every read audited like the registered name, found or
     * not; the value is personal data and is not logged.
     */
    @GetMapping("/{lookupId}/payee")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.write')")
    ResponseEntity<PayeeDto> payee(@PathVariable String lookupId) {
        Caller caller = Caller.current();
        ProxyLookup l;
        try {
            l = lookups.get(caller.tenantId(), lookupId);
        } catch (ProxyLookupNotFound e) {
            nameReads.record(caller.tenantId(), lookupId, caller.subject(), false, clock.instant(), RegisteredNameReadAudit.PAYEE);
            throw e;
        }
        nameReads.record(caller.tenantId(), lookupId, caller.subject(), true, clock.instant(), RegisteredNameReadAudit.PAYEE);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(new PayeeDto(l.lookupId(), l.tenantId(), l.partyId(), l.status().name(), l.proxyType(), l.proxyValue(), l.bankCode()));
    }

    record PayeeDto(String lookupId, String tenantId, String partyId, String status, String scheme, String value, String bankCode) {
        @Override
        public String toString() {
            return "PayeeDto[lookupId=" + lookupId + "]";
        }
    }

    @PostMapping("/{lookupId}:confirm")
    @PreAuthorize("hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')")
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

    /** The tilde prefix is reserved for the tenant-wide counter ({@link ProxyLookupPolicy#TENANT_COUNTER}); a client may not use it. */
    private static void requireNotReserved(String partyId) {
        if (partyId.trim().startsWith(ProxyLookupPolicy.RESERVED_PREFIX)) {
            throw ProblemException.validation("partyId", "must not start with " + ProxyLookupPolicy.RESERVED_PREFIX);
        }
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
