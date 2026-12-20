package com.horus.bap.paymenthubacl.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Control API of the {@code simulated} hub, for tests and the demo script. It is not part of the {@code /hub/v1}
 * contract; it exists only when {@code acl.payment-hub.simulated.control-enabled=true} and needs {@code svc:payment-hub-acl.simulate}.
 * Each call acts on the caller's tenant only.
 */
@RestController
@Profile("simulator")
@ConditionalOnProperty(prefix = "acl.payment-hub.simulated", name = "control-enabled", havingValue = "true")
class SimulatorController {

    private static final Set<String> PROXY_TYPES = Set.of("MOBILE", "NRIC", "UEN", "VPA", "FOREIGN_MOBILE");

    private static final Set<String> SERVICE_LEVELS = Set.of("INSTANT", "GIRO", "HIGH_VALUE", "XB_PAYNOW", "SWIFT");

    private static final Set<String> LOOKUP_FAULTS = Set.of("NONE", "TIMEOUT", "UNAVAILABLE", "RATE_LIMITED");

    private final HubSimulatorControl control;

    SimulatorController(HubSimulatorControl control) {
        this.control = control;
    }

    record ScriptDto(String endToEndId, String scenario, String isoReasonCode, Long delaySeconds, List<String> sequence,
                     String recallAnswer) {
    }

    record WindowDto(String state, Set<String> serviceLevels, Long durationSeconds, String pendingAs) {
    }

    record ProxyDto(String proxyType, String proxyValue, String maskedName, String bankCode) {
    }

    record AmountDto(String currency, Long amountMinor) {
    }

    record CreditDto(String hubMessageId, String accountId, AmountDto amount, String counterpartyNameMasked, String serviceLevel) {
    }

    record InjectOrderDto(String endToEndId, AmountDto amount, String hubStatus, String serviceLevel, String businessDate,
                          String settlementCycle) {
    }

    record ClockDto(Long durationSeconds) {
    }

    record LookupFaultDto(String fault) {
    }

    record ModeDto(Boolean statusPush, Boolean honoursValidUntil, Boolean consumesHold) {
    }

    @PostMapping("/hub/v1/simulator/scripts")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Void> script(@RequestBody ScriptDto body) {
        control.script(Caller.current().tenantId(), new HubSimulatorControl.Script(body.endToEndId(), body.scenario(),
                body.isoReasonCode(), body.delaySeconds() == null ? null : Duration.ofSeconds(body.delaySeconds()),
                body.sequence(), body.recallAnswer()));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/hub/v1/simulator/windows")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Void> openWindow(@RequestBody WindowDto body) {
        control.openWindow(Caller.current().tenantId(), body.state(), body.serviceLevels(),
                body.durationSeconds() == null ? null : Duration.ofSeconds(body.durationSeconds()), body.pendingAs());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/hub/v1/simulator/windows")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    Map<String, Integer> closeWindow() {
        return Map.of("released", control.closeWindow(Caller.current().tenantId()));
    }

    @PutMapping("/hub/v1/simulator/mode")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    Map<String, String> mode(@RequestBody ModeDto body) {
        String tenant = Caller.current().tenantId();
        control.mode(tenant, body.statusPush(), body.honoursValidUntil(), body.consumesHold());
        return Map.of("hub", control.describe(tenant));
    }

    @PutMapping("/hub/v1/simulator/lookup-fault")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Void> lookupFault(@RequestBody LookupFaultDto body) {
        if (body == null || body.fault() == null || !LOOKUP_FAULTS.contains(body.fault())) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the control API.",
                    List.of(new ProblemBody.Violation("fault", "INVALID", "must be NONE, TIMEOUT, UNAVAILABLE or RATE_LIMITED")));
        }
        control.lookupFault(Caller.current().tenantId(), body.fault());
        return ResponseEntity.noContent().build();
    }

    @PutMapping("/hub/v1/simulator/proxies")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Void> setProxy(@RequestBody ProxyDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.proxyType() == null || !PROXY_TYPES.contains(body.proxyType())) {
            v.add(new ProblemBody.Violation("proxyType", "INVALID", "must be MOBILE, NRIC, UEN, VPA or FOREIGN_MOBILE"));
        }
        if (body == null || body.proxyValue() == null || body.proxyValue().isBlank()) {
            v.add(new ProblemBody.Violation("proxyValue", "REQUIRED", "is required"));
        }
        if (body == null || body.maskedName() == null || body.maskedName().isBlank()) {
            v.add(new ProblemBody.Violation("maskedName", "REQUIRED", "is required"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the control API.", v);
        }
        try {
            boolean added = control.setProxy(Caller.current().tenantId(), body.proxyType(), body.proxyValue(), body.maskedName(),
                    body.bankCode());
            return ResponseEntity.status(added ? 201 : 204).build();
        } catch (IllegalArgumentException e) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", e.getMessage(),
                    List.of(new ProblemBody.Violation("bankCode", "REQUIRED", "is required for a new entry")));
        }
    }

    /** One incoming credit into one of the bank's accounts (#275): the hub's camt.054 as one {@code credit.received} event. */
    @PostMapping("/hub/v1/simulator/credits")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Map<String, String>> credit(@RequestBody CreditDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.accountId() == null || body.accountId().isBlank() || body.accountId().length() > 64) {
            v.add(new ProblemBody.Violation("accountId", "REQUIRED", "is required, at most 64 characters"));
        }
        if (body == null || body.amount() == null || body.amount().currency() == null
                || !knownCurrency(body.amount().currency()) || body.amount().amountMinor() == null || body.amount().amountMinor() < 1) {
            v.add(new ProblemBody.Violation("amount", "INVALID", "needs a three-letter currency and amountMinor of at least 1"));
        }
        if (body != null && body.serviceLevel() != null && !SERVICE_LEVELS.contains(body.serviceLevel())) {
            v.add(new ProblemBody.Violation("serviceLevel", "INVALID", "must be INSTANT, GIRO, HIGH_VALUE, XB_PAYNOW or SWIFT"));
        }
        if (body != null && body.hubMessageId() != null && !body.hubMessageId().matches("[A-Za-z0-9._:-]{1,64}")) {
            v.add(new ProblemBody.Violation("hubMessageId", "INVALID", "must be 1 to 64 letters, digits or . _ : -"));
        }
        if (body != null && body.counterpartyNameMasked() != null && body.counterpartyNameMasked().length() > 140) {
            v.add(new ProblemBody.Violation("counterpartyNameMasked", "INVALID", "must be at most 140 characters"));
        }
        if (!v.isEmpty()) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the control API.", v);
        }
        String id = control.creditAccount(Caller.current().tenantId(), new HubSimulatorControl.Credit(body.hubMessageId(),
                body.accountId(), com.horus.bap.commons.money.Money.ofMinor(body.amount().currency(), body.amount().amountMinor()),
                body.counterpartyNameMasked(), body.serviceLevel()));
        return ResponseEntity.accepted().body(Map.of("hubMessageId", id));
    }

    /** An order the ACL never forwarded, for the reconciliation demo (#351). */
    @PostMapping("/hub/v1/simulator/orders")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Map<String, String>> injectOrder(@RequestBody InjectOrderDto body) {
        List<ProblemBody.Violation> v = new ArrayList<>();
        if (body == null || body.endToEndId() == null || body.endToEndId().isBlank() || body.endToEndId().length() > 35) {
            v.add(new ProblemBody.Violation("endToEndId", "REQUIRED", "is required, at most 35 characters"));
        }
        if (body == null || body.amount() == null || body.amount().currency() == null
                || !knownCurrency(body.amount().currency()) || body.amount().amountMinor() == null || body.amount().amountMinor() < 1) {
            v.add(new ProblemBody.Violation("amount", "INVALID", "needs a three-letter currency and amountMinor of at least 1"));
        }
        if (body != null && body.hubStatus() != null && !Set.of("ACTC", "ACCP", "PDNG", "ACSP", "ACSC", "RJCT").contains(body.hubStatus())) {
            v.add(new ProblemBody.Violation("hubStatus", "INVALID", "must be ACTC, ACCP, PDNG, ACSP, ACSC or RJCT"));
        }
        if (body != null && body.serviceLevel() != null && !SERVICE_LEVELS.contains(body.serviceLevel())) {
            v.add(new ProblemBody.Violation("serviceLevel", "INVALID", "must be INSTANT, GIRO, HIGH_VALUE, XB_PAYNOW or SWIFT"));
        }
        if (body != null && body.settlementCycle() != null && body.settlementCycle().length() > 32) {
            v.add(new ProblemBody.Violation("settlementCycle", "INVALID", "must be at most 32 characters"));
        }
        java.time.LocalDate date = null;
        if (body != null && body.businessDate() != null) {
            try {
                date = java.time.LocalDate.parse(body.businessDate());
            } catch (java.time.format.DateTimeParseException e) {
                v.add(new ProblemBody.Violation("businessDate", "INVALID", "must be a date, yyyy-mm-dd"));
            }
        }
        if (!v.isEmpty()) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the control API.", v);
        }
        String ref = control.injectOrder(Caller.current().tenantId(), new HubSimulatorControl.InjectedOrder(body.endToEndId(),
                com.horus.bap.commons.money.Money.ofMinor(body.amount().currency(), body.amount().amountMinor()),
                body.hubStatus(), body.serviceLevel(), date, body.settlementCycle()));
        return ResponseEntity.status(201).body(Map.of("hubReference", ref));
    }

    /** Moves the hub's and the linked core's clock forward and runs what became due (#353). */
    @PostMapping("/hub/v1/simulator/clock:advance")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    Map<String, Object> advanceClock(@RequestBody ClockDto body) {
        if (body == null || body.durationSeconds() == null || body.durationSeconds() < 1 || body.durationSeconds() > 2_678_400L) {
            throw new ProblemException(400, "VALIDATION_FAILED", "Validation failed", "The request does not match the control API.",
                    List.of(new ProblemBody.Violation("durationSeconds", "INVALID", "must be between 1 and 2678400")));
        }
        HubSimulatorControl.ClockMove m = control.advanceClock(Caller.current().tenantId(), Duration.ofSeconds(body.durationSeconds()));
        return Map.of("now", m.now().toString(), "businessDate", m.businessDate().toString(), "stepsRun", m.stepsRun());
    }

    private static boolean knownCurrency(String code) {
        try {
            java.util.Currency.getInstance(code);
            return code.matches("[A-Z]{3}");
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    @GetMapping("/hub/v1/simulator")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    Map<String, String> describe() {
        return Map.of("hub", control.describe(Caller.current().tenantId()));
    }

    @PostMapping("/hub/v1/simulator:reset")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment-hub-acl.simulate')")
    ResponseEntity<Void> reset() {
        control.reset(Caller.current().tenantId());
        return ResponseEntity.noContent().build();
    }
}
