package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.in.ProxyRegistrationsUseCase;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway.Registered;
import com.horus.bap.paymentsbff.domain.model.ProxyRegistration;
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

/** "Receive with PayNow": link, list and remove the signed-in customer's proxies. The customer is the token's; no body names one. */
@RestController
@RequestMapping("/v1/payments/proxy-registrations")
class ProxyRegistrationsController {

    private final ProxyRegistrationsUseCase registrations;

    ProxyRegistrationsController(ProxyRegistrationsUseCase registrations) {
        this.registrations = registrations;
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
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<RegistrationDto> register(@RequestHeader("Idempotency-Key") String key, @RequestBody RegisterRequest b) {
        if (b == null || blank(b.proxyType()) || blank(b.proxyValue()) || blank(b.accountId()) || blank(b.stepUpToken())) {
            throw ProblemException.validation("body", "proxyType, proxyValue, accountId and stepUpToken are required");
        }
        Caller caller = Caller.current();
        Registered done = registrations.register(caller.tenantId(), caller.requireCustomer(), key, b.proxyType(), b.proxyValue(), b.accountId(),
                b.stepUpToken());
        RegistrationDto body = RegistrationDto.of(done.registration());
        if (done.replayed()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(body);
        }
        return ResponseEntity.created(URI.create("/v1/payments/proxy-registrations/" + body.registrationId())).body(body);
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    RegistrationList list() {
        Caller caller = Caller.current();
        return new RegistrationList(registrations.list(caller.tenantId(), caller.requireCustomer()).stream().map(RegistrationDto::of).toList());
    }

    @DeleteMapping("/{registrationId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<Void> remove(@RequestHeader("Idempotency-Key") String key, @PathVariable String registrationId) {
        Caller caller = Caller.current();
        registrations.remove(caller.tenantId(), caller.requireCustomer(), key, registrationId);
        return ResponseEntity.noContent().build();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
