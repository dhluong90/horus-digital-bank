package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ProxyRegistrationUseCase;
import com.horus.bap.payments.domain.model.ProxyRegistration;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.ObjectMapper;

/**
 * PayNow proxy registrations (#295). Called by {@code payments-bff} with its service token for the customer in
 * {@code X-Customer-Id}; the customer is never in a body, and another customer's registration id answers the same 404 as an
 * unknown one. The hub and iam are called outside any transaction; an answer is stored only after the effect committed.
 */
@RestController
@RequestMapping("/api/v1/proxy-registrations")
class ProxyRegistrationController {

    private static final String WRITE = "hasAnyAuthority('SCOPE_svc:payments.write', 'SCOPE_svc:payments.customer.write')";
    private static final String READ = "hasAnyAuthority('SCOPE_svc:payments.read', 'SCOPE_svc:payments.customer.read')";
    private static final int MAX_VALUE = 64;
    private static final int MAX_TOKEN = 100;

    private final ProxyRegistrationUseCase registrations;
    private final Idempotency idempotency;
    private final ObjectMapper json;

    ProxyRegistrationController(ProxyRegistrationUseCase registrations, Idempotency idempotency, ObjectMapper json) {
        this.registrations = registrations;
        this.idempotency = idempotency;
        this.json = json;
    }

    record RegisterRequest(String proxyType, String proxyValue, String accountId, String stepUpToken) {
    }

    record RegistrationDto(String registrationId, String proxyType, String maskedProxy, String accountId, String maskedName,
                           Instant registeredAt) {
        static RegistrationDto of(ProxyRegistration r) {
            return new RegistrationDto(r.registrationId(), r.proxyType(), r.maskedProxy(), r.accountId(), r.maskedName(), r.registeredAt());
        }
    }

    record RegistrationList(List<RegistrationDto> registrations) {
    }

    @PostMapping
    @PreAuthorize(WRITE)
    ResponseEntity<RegistrationDto> register(@RequestHeader("Idempotency-Key") String key, @RequestBody RegisterRequest b) {
        if (b == null || blank(b.proxyType()) || blank(b.proxyValue()) || blank(b.accountId()) || blank(b.stepUpToken())) {
            throw ProblemException.validation("body", "proxyType, proxyValue, accountId and stepUpToken are required");
        }
        if (b.proxyValue().length() > MAX_VALUE) {
            throw ProblemException.validation("proxyValue", "must be at most " + MAX_VALUE + " characters");
        }
        if (b.stepUpToken().length() > MAX_TOKEN) {
            throw ProblemException.validation("stepUpToken", "must be at most " + MAX_TOKEN + " characters");
        }
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        // The token is not stored: the fingerprint holds only a SHA-256 of it (a 256-bit random value).
        String text = String.join("|", "registerProxy", customer, b.proxyType().trim(), b.proxyValue().trim(), b.accountId().trim(),
                Idempotency.hash(b.stepUpToken()));
        Idempotency.Claim claim = idempotency.claim(tenant, "registerProxy", key, Idempotency.hash(text));
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), RegistrationDto.class));
        }
        RegistrationDto body;
        try {
            body = RegistrationDto.of(registrations.register(tenant, customer, key, b.proxyType(), b.proxyValue(), b.accountId().trim(),
                    b.stepUpToken(), Correlation.current()));
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, "registerProxy", key);
            throw e;
        }
        idempotency.complete(tenant, "registerProxy", key, 201, json.writeValueAsString(body));
        return ResponseEntity.created(URI.create("/api/v1/proxy-registrations/" + body.registrationId())).body(body);
    }

    @GetMapping
    @PreAuthorize(READ)
    RegistrationList list() {
        Caller caller = Caller.current();
        return new RegistrationList(registrations.list(caller.tenantId(), caller.requireCustomer()).stream().map(RegistrationDto::of).toList());
    }

    @DeleteMapping("/{registrationId}")
    @PreAuthorize(WRITE)
    ResponseEntity<Void> remove(@PathVariable String registrationId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        Idempotency.Claim claim = idempotency.claim(tenant, "removeProxy", key,
                Idempotency.hash(String.join("|", "removeProxy", customer, registrationId)));
        if (claim.replay()) {
            return ResponseEntity.noContent().header("Idempotency-Replayed", "true").build();
        }
        try {
            registrations.remove(tenant, customer, key, registrationId, Correlation.current());
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, "removeProxy", key);
            throw e;
        }
        idempotency.complete(tenant, "removeProxy", key, 204, "{}");
        return ResponseEntity.noContent().build();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
