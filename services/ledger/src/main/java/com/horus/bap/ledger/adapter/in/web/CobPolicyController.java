package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.ledger.adapter.in.web.Dtos.CobPolicyDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.CobPolicyRequest;
import com.horus.bap.ledger.application.port.in.TenantPolicyUseCase;
import com.horus.bap.ledger.application.port.in.TenantPolicyUseCase.ConfigureCobPolicy;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.ZoneId;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Per-tenant close-of-business policy configuration and lookup (W33). */
@RestController
@RequestMapping("/api/v1/cob-policies")
class CobPolicyController {

    private final TenantPolicyUseCase policies;
    private final IdempotentExecutor idempotent;
    private final Clock clock;

    CobPolicyController(TenantPolicyUseCase policies, IdempotentExecutor idempotent, Clock clock) {
        this.policies = policies;
        this.idempotent = idempotent;
        this.clock = clock;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    CobPolicyDto get() {
        Caller caller = Caller.current();
        return CobPolicyDto.of(policies.policyOf(caller.tenantId()), clock.instant());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<CobPolicyDto> configure(@RequestHeader("Idempotency-Key") String key,
                                           @RequestBody CobPolicyRequest body) {
        if (body == null) {
            throw ProblemException.validation("body", "is required");
        }
        String zone = body.timeZone() == null || body.timeZone().isBlank() ? "Asia/Singapore" : body.timeZone();
        try {
            ZoneId.of(zone);
        } catch (DateTimeException e) {
            throw ProblemException.validation("timeZone", "must be a valid IANA time zone");
        }
        String policyMode = body.cobPolicy() == null || body.cobPolicy().isBlank() ? "REJECT" : body.cobPolicy();
        if (!"REJECT".equals(policyMode) && !"STAND_IN".equals(policyMode)) {
            throw ProblemException.validation("cobPolicy", "must be REJECT or STAND_IN");
        }
        boolean cobOpen = Boolean.TRUE.equals(body.cobOpen());
        Caller caller = Caller.current();
        String fingerprint = "cob|" + zone + "|" + cobOpen + "|" + body.cobStart() + "|" + body.cobEnd() + "|" + policyMode;
        var res = idempotent.execute(caller.tenantId(), "configureCobPolicy", key, fingerprint, 200, CobPolicyDto.class,
                () -> CobPolicyDto.of(policies.configure(new ConfigureCobPolicy(caller.tenantId(), zone, cobOpen,
                        body.cobStart(), body.cobEnd(), policyMode)), clock.instant()));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(res.status());
        if (res.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(res.body());
    }
}
