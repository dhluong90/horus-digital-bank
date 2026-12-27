package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.KillSwitchChangeDto;
import com.horus.bap.payments.adapter.in.web.Dtos.KillSwitchChangeListDto;
import com.horus.bap.payments.adapter.in.web.Dtos.ProposeKillSwitchChangeRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.RejectKillSwitchChangeRequest;
import com.horus.bap.payments.adapter.in.web.Dtos.TypeKillSwitchDto;
import com.horus.bap.payments.adapter.in.web.Dtos.TypeKillSwitchListDto;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase.Approve;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase.Propose;
import com.horus.bap.payments.application.port.in.KillSwitchUseCase.Reject;
import com.horus.bap.payments.domain.model.KillSwitchChangeStatus;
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

/**
 * Kill switch per payment type for every customer: one operator proposes, a checker approves or rejects (#305, D-101, D-150). Every
 * route takes an operator session only; a customer, exchanged or service token is refused with 403.
 */
@RestController
@RequestMapping("/api/v1")
class KillSwitchController {

    private static final String OPERATOR = " and @operatorSession.allows(authentication)";

    private final KillSwitchUseCase switches;
    private final IdempotentExecutor idempotent;

    KillSwitchController(KillSwitchUseCase switches, IdempotentExecutor idempotent) {
        this.switches = switches;
        this.idempotent = idempotent;
    }

    @PostMapping("/kill-switch-changes")
    @PreAuthorize("hasAuthority('SCOPE_payments:operator') and @operatorSession.allows(authentication)")
    ResponseEntity<KillSwitchChangeDto> propose(
        @RequestHeader("Idempotency-Key") String key,
        @RequestBody ProposeKillSwitchChangeRequest b
    ) {
        if (b == null || isBlank(b.paymentType())) {
            throw ProblemException.validation("paymentType", "paymentType is required");
        }
        if (b.killSwitch() == null) {
            throw ProblemException.validation("killSwitch", "killSwitch is required");
        }
        if (isBlank(b.reason())) {
            throw ProblemException.validation("reason", "reason is required");
        }
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        String fingerprint = String.join("|", "proposeKillSwitch", b.paymentType().trim(), String.valueOf(b.killSwitch()),
            b.reason().trim());
        Result<KillSwitchChangeDto> res = idempotent.execute(caller.tenantId(), "proposeKillSwitch", key, fingerprint, 201,
            KillSwitchChangeDto.class, () -> KillSwitchChangeDto.of(switches.propose(new Propose(caller.tenantId(),
                b.paymentType(), b.killSwitch(), b.reason(), actor, Correlation.current()))));
        return answer(res);
    }

    @GetMapping("/kill-switch-changes")
    @PreAuthorize("hasAuthority('SCOPE_payments:operator')" + OPERATOR)
    KillSwitchChangeListDto list(@RequestParam(required = false) KillSwitchChangeStatus status) {
        return new KillSwitchChangeListDto(switches.list(Caller.current().tenantId(), status).stream()
            .map(KillSwitchChangeDto::of).toList());
    }

    @GetMapping("/kill-switch-changes/{changeId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:operator')" + OPERATOR)
    ResponseEntity<KillSwitchChangeDto> get(@PathVariable String changeId) {
        KillSwitchChangeDto dto = KillSwitchChangeDto.of(switches.get(Caller.current().tenantId(), changeId));
        return ResponseEntity.ok().eTag(etag(dto.version())).body(dto);
    }

    @PostMapping("/kill-switch-changes/{changeId}:approve")
    @PreAuthorize("hasAuthority('SCOPE_payments:operator')" + OpsAuth.BY_CHECKER)
    ResponseEntity<KillSwitchChangeDto> approve(
        @PathVariable String changeId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch
    ) {
        long expected = BlockVersion.parse(ifMatch);
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<KillSwitchChangeDto> res = idempotent.execute(caller.tenantId(), "approveKillSwitch", key,
            "approveKillSwitch|" + changeId + "|" + expected, 200, KillSwitchChangeDto.class,
            () -> KillSwitchChangeDto.of(switches.approve(new Approve(caller.tenantId(), changeId, expected, actor,
                Correlation.current()))));
        return answer(res);
    }

    @PostMapping("/kill-switch-changes/{changeId}:reject")
    @PreAuthorize("hasAuthority('SCOPE_payments:operator')" + OpsAuth.BY_CHECKER)
    ResponseEntity<KillSwitchChangeDto> reject(
        @PathVariable String changeId,
        @RequestHeader("Idempotency-Key") String key,
        @RequestHeader(value = "If-Match", required = false) String ifMatch,
        @RequestBody RejectKillSwitchChangeRequest b
    ) {
        long expected = BlockVersion.parse(ifMatch);
        if (b == null || isBlank(b.reason())) {
            throw ProblemException.validation("reason", "reason is required");
        }
        Caller caller = Caller.current();
        String actor = actorOf(caller);
        Result<KillSwitchChangeDto> res = idempotent.execute(caller.tenantId(), "rejectKillSwitch", key,
            "rejectKillSwitch|" + changeId + "|" + expected + "|" + b.reason().trim(), 200, KillSwitchChangeDto.class,
            () -> KillSwitchChangeDto.of(switches.reject(new Reject(caller.tenantId(), changeId, expected, b.reason(), actor,
                Correlation.current()))));
        return answer(res);
    }

    @GetMapping("/kill-switches")
    @PreAuthorize("hasAuthority('SCOPE_payments:operator')" + OPERATOR)
    TypeKillSwitchListDto inForce() {
        return new TypeKillSwitchListDto(switches.switches(Caller.current().tenantId()).stream().map(TypeKillSwitchDto::of).toList(),
            switches.switchableTypes());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String etag(long version) {
        return "\"" + version + "\"";
    }

    private static String actorOf(Caller caller) {
        return caller.subject() != null && !caller.subject().isBlank() ? caller.subject() : "operator";
    }

    private static ResponseEntity<KillSwitchChangeDto> answer(Result<KillSwitchChangeDto> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status()).eTag(etag(result.body().version()));
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
