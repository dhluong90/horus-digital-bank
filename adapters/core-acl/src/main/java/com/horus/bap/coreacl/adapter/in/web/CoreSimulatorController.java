package com.horus.bap.coreacl.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.coreacl.application.port.in.CoreSimulatorControl;
import com.horus.bap.coreacl.application.port.in.CoreSimulatorControl.Booking;
import com.horus.bap.coreacl.application.port.in.CoreSimulatorControl.BookingRequest;
import com.horus.bap.coreacl.domain.model.CoreAccount;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Control API of the {@code simulated} core, for tests and the demo script. It is not part of the {@code /core/v1}
 * contract; it exists only when {@code acl.core.simulated.control-enabled=true} and needs {@code svc:core-acl.simulate}. Each call
 * acts on the caller's tenant only.
 */
@RestController
@Profile("simulator")
@ConditionalOnProperty(prefix = "acl.core.simulated", name = "control-enabled", havingValue = "true")
class CoreSimulatorController {

    private final CoreSimulatorControl control;

    CoreSimulatorController(CoreSimulatorControl control) {
        this.control = control;
    }

    record ModeDto(Boolean available, Boolean nativeIdempotency) {
    }

    record TimeoutDto(String when) {
    }

    record AccountDto(String status, List<String> restrictions, Long balanceMinor) {
    }

    @PutMapping("/core/v1/simulator/mode")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    Map<String, String> mode(@RequestBody ModeDto body) {
        String tenant = Caller.current().tenantId();
        control.mode(tenant, body.available(), body.nativeIdempotency());
        return Map.of("core", control.describe(tenant));
    }

    @PostMapping("/core/v1/simulator/next-place-timeout")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    ResponseEntity<Void> nextPlaceTimesOut(@RequestBody TimeoutDto body) {
        control.nextPlaceTimesOut(Caller.current().tenantId(), body.when());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/core/v1/simulator/holds/{holdId}:consume")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    ResponseEntity<Void> consume(@PathVariable String holdId) {
        control.consume(Caller.current().tenantId(), holdId);
        return ResponseEntity.noContent().build();
    }

    record AmountDto(String currency, Long amountMinor) {
    }

    record BookingDto(String reference, String direction, AmountDto amount, String holdId, String entryType, String counterpartyName,
                      String payerNote, String description, String endToEndId) {
    }

    record AccountView(String accountId, String currency, String status, List<String> restrictions, long balanceMinor,
                       long availableMinor) {
    }

    record BookingView(String reference, String accountId, String direction, AmountDto amount, String holdId, boolean replayed,
                       long balanceMinor, long availableMinor) {
    }

    @GetMapping("/core/v1/simulator/accounts/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    AccountView view(@PathVariable String accountId) {
        CoreAccount a = control.view(Caller.current().tenantId(), accountId);
        return new AccountView(a.accountId(), a.currency(), a.status(), a.restrictions(), a.balance().minorUnits(),
                a.availableBalance().minorUnits());
    }

    @PostMapping("/core/v1/simulator/accounts/{accountId}/bookings")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    ResponseEntity<BookingView> book(@PathVariable String accountId, @RequestBody BookingDto body) {
        if (body.amount() == null || body.amount().currency() == null || body.amount().amountMinor() == null) {
            throw ProblemException.validation("amount", "currency and amountMinor are required");
        }
        Money amount;
        try {
            amount = Money.ofMinor(body.amount().currency(), body.amount().amountMinor());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("amount.currency", "must be an ISO 4217 code");
        }
        Booking b = control.book(Caller.current().tenantId(), accountId,
                new BookingRequest(body.reference(), body.direction(), amount, body.holdId(), body.entryType(),
                        body.counterpartyName(), body.payerNote(), body.description(), body.endToEndId()));
        BookingView view = new BookingView(b.reference(), b.accountId(), b.direction(),
                new AmountDto(b.amount().currency().getCurrencyCode(), b.amount().minorUnits()), b.holdId(), b.replayed(),
                b.balance().minorUnits(), b.availableBalance().minorUnits());
        return ResponseEntity.status(b.replayed() ? 200 : 201).body(view);
    }

    @PutMapping("/core/v1/simulator/accounts/{accountId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    ResponseEntity<Void> account(@PathVariable String accountId, @RequestBody AccountDto body) {
        control.account(Caller.current().tenantId(), accountId, body.status(), body.restrictions(), body.balanceMinor());
        return ResponseEntity.noContent().build();
    }

    record ClockDto(Long durationSeconds) {
    }

    /** Moves the core's clock, and so its business date, forward (#353). */
    @PostMapping("/core/v1/simulator/clock:advance")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    Map<String, String> advanceClock(@RequestBody ClockDto body) {
        if (body == null || body.durationSeconds() == null || body.durationSeconds() < 1 || body.durationSeconds() > 2_678_400) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "durationSeconds must be between 1 and 2678400.");
        }
        java.time.Instant now = control.advanceClock(java.time.Duration.ofSeconds(body.durationSeconds()));
        return Map.of("now", now.toString(), "businessDate", java.time.LocalDate.ofInstant(now, java.time.ZoneOffset.UTC).toString());
    }

    @GetMapping("/core/v1/simulator")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    Map<String, String> describe() {
        return Map.of("core", control.describe(Caller.current().tenantId()));
    }

    @PostMapping("/core/v1/simulator:reset")
    @PreAuthorize("hasAuthority('SCOPE_svc:core-acl.simulate')")
    ResponseEntity<Void> reset() {
        control.reset(Caller.current().tenantId());
        return ResponseEntity.noContent().build();
    }
}
