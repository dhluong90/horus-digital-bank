package com.horus.bap.paymenthubacl.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.paymenthubacl.application.port.in.HubSimulatorControl;
import java.time.Duration;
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

    private final HubSimulatorControl control;

    SimulatorController(HubSimulatorControl control) {
        this.control = control;
    }

    record ScriptDto(String endToEndId, String scenario, String isoReasonCode, Long delaySeconds, List<String> sequence,
                     String recallAnswer) {
    }

    record WindowDto(String state, Set<String> serviceLevels, Long durationSeconds, String pendingAs) {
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
