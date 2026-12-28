package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OpsDtos.AuditDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.CaseDetailDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.CaseDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.HubCheckDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.MoneyCaseDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.Page;
import com.horus.bap.payments.application.port.in.RepairUseCase;
import com.horus.bap.payments.config.OpsAccess;
import com.horus.bap.payments.config.OpsProperties;
import com.horus.bap.payments.config.OpsSla;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import com.horus.bap.payments.domain.model.ops.RepairCase;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The four-eyes repair queue (#328, D-124 to D-126). The person is always the signed-in operator, never a field of a body; the second
 * person is a different checker (the service refuses the same person, and the table does too).
 */
@RestController
@RequestMapping("/api/v1/repair-cases")
class RepairController {

    private final RepairUseCase repair;
    private final IdempotentExecutor idempotent;
    private final OpsIdempotency outside;
    private final OpsAccess access;
    private final OpsSla sla;
    private final OpsProperties props;

    RepairController(RepairUseCase repair, IdempotentExecutor idempotent, OpsIdempotency outside, OpsAccess access, OpsSla sla, OpsProperties props) {
        this.sla = sla;
        this.props = props;
        this.repair = repair;
        this.idempotent = idempotent;
        this.outside = outside;
        this.access = access;
    }

    record OpenRequest(String paymentId, String kind, String reasonCode, String reasonText) {
    }

    record PrepareRequest(String action, String reasonCode, String note, String hubCheckId) {
    }

    record NoteRequest(String note) {
    }

    record ReasonRequest(String reason) {
    }

    /** Opened by the process for a payment it cannot settle by itself; an open case of the payment is returned instead of a second one. */
    @PostMapping
    @PreAuthorize(OpsAuth.PROCESS_WRITE)
    ResponseEntity<CaseDto> open(@RequestHeader("Idempotency-Key") String key, @RequestBody OpenRequest b) {
        if (b == null || isBlank(b.paymentId()) || isBlank(b.kind())) {
            throw ProblemException.validation("body", "paymentId and kind are required");
        }
        Caller caller = Caller.current();
        return OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "openRepairCase", key,
                "open|" + b.paymentId() + "|" + b.kind() + "|" + b.reasonCode(), 201, CaseDto.class,
                () -> CaseDto.of(repair.open(new RepairUseCase.Open(caller.tenantId(), b.paymentId().trim(), b.kind().trim(), b.reasonCode(),
                        b.reasonText(), Correlation.current())), sla)));
    }

    @GetMapping
    @PreAuthorize(OpsAuth.CASE_READ)
    Page<CaseDto> list(@RequestParam(required = false) String status, @RequestParam(required = false) String kind,
                       @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "25") int limit) {
        RepairCase.Status s = null;
        if (!isBlank(status)) {
            try {
                s = RepairCase.Status.valueOf(status);
            } catch (IllegalArgumentException e) {
                throw ProblemException.validation("status", "status must be OPEN, AWAITING_APPROVAL or DONE");
            }
        }
        if (limit < 1 || limit > 200) {
            throw ProblemException.validation("limit", "limit must be 1 to 200");
        }
        return Page.of(repair.list(Caller.current().tenantId(), s, kind, cursor, limit), c -> CaseDto.of(c, sla));
    }

    @GetMapping("/{caseId}")
    @PreAuthorize(OpsAuth.CASE_READ)
    CaseDetailDto get(@PathVariable String caseId) {
        RepairUseCase.Detail d = repair.detail(Caller.current().tenantId(), caseId);
        return new CaseDetailDto(CaseDto.of(d.repairCase(), sla), d.hubChecks().stream().map(HubCheckDto::of).toList(),
                d.audit().stream().map(a -> new AuditDto(a.action(), a.actor(), a.actorName(), a.actorRole(), a.otherActor(), a.otherName(),
                        a.detail(), a.at())).toList(),
                d.moneyCase() == null ? null : MoneyCaseDto.of(d.moneyCase(), sla), props.repair().failedReasons());
    }

    @PostMapping("/{caseId}:claim")
    @PreAuthorize(OpsAuth.MAKE)
    ResponseEntity<CaseDto> claim(@PathVariable String caseId, @RequestHeader("Idempotency-Key") String key, Authentication auth) {
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        return OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "claimRepairCase", key, "claim|" + caseId + "|" + actor.id(), 200,
                CaseDto.class, () -> CaseDto.of(repair.claim(caller.tenantId(), caseId, actor, Correlation.current()), sla)));
    }

    @PostMapping("/{caseId}:release-lease")
    @PreAuthorize(OpsAuth.MAKE_OR_CHECK)
    ResponseEntity<CaseDto> releaseLease(@PathVariable String caseId, @RequestHeader("Idempotency-Key") String key, Authentication auth) {
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        return OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "releaseRepairLease", key, "release|" + caseId + "|" + actor.id(), 200,
                CaseDto.class, () -> CaseDto.of(repair.releaseLease(caller.tenantId(), caseId, actor, Correlation.current()), sla)));
    }

    /** Asks the hub for the order's status and stores the answer. The hub call runs outside any transaction. */
    @PostMapping("/{caseId}:check-hub")
    @PreAuthorize(OpsAuth.MAKE)
    ResponseEntity<HubCheckDto> checkHub(@PathVariable String caseId, @RequestHeader("Idempotency-Key") String key, Authentication auth) {
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        return outside.outside(caller.tenantId(), "checkRepairHub", key, "check|" + caseId + "|" + actor.id(), 200, HubCheckDto.class,
                () -> HubCheckDto.of(repair.checkHub(caller.tenantId(), caseId, actor, Correlation.current())));
    }

    @PostMapping("/{caseId}:prepare")
    @PreAuthorize(OpsAuth.MAKE)
    ResponseEntity<CaseDto> prepare(@PathVariable String caseId, @RequestHeader("Idempotency-Key") String key, @RequestBody PrepareRequest b,
                                    Authentication auth) {
        if (b == null || isBlank(b.action())) {
            throw ProblemException.validation("action", "action is required");
        }
        RepairCase.Action action;
        try {
            action = RepairCase.Action.valueOf(b.action());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("action", "action must be one of RELEASE, RESOLVE_SETTLED, RESOLVE_FAILED, RAISE_MONEY_CASE");
        }
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        return OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "prepareRepairCase", key,
                String.join("|", "prepare", caseId, actor.id(), b.action(), String.valueOf(b.reasonCode()), String.valueOf(b.note()),
                        String.valueOf(b.hubCheckId())), 200, CaseDto.class,
                () -> CaseDto.of(repair.prepare(caller.tenantId(), caseId, actor,
                        new RepairUseCase.Prepare(action, b.reasonCode(), b.note(), b.hubCheckId()), Correlation.current()), sla)));
    }

    /** May ask the hub again when the stored answer is old, so the claim and the effect keep their own transactions. */
    @PostMapping("/{caseId}:approve")
    @PreAuthorize(OpsAuth.CHECK)
    ResponseEntity<CaseDto> approve(@PathVariable String caseId, @RequestHeader("Idempotency-Key") String key,
                                    @RequestHeader(value = "If-Match", required = false) String ifMatch,
                                    @RequestBody(required = false) NoteRequest b, Authentication auth) {
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        String note = b == null ? null : b.note();
        Long read = readVersion(ifMatch);
        return outside.outside(caller.tenantId(), "approveRepairCase", key, "approve|" + caseId + "|" + actor.id() + "|" + note + asRead(read), 200,
                CaseDto.class, () -> CaseDto.of(repair.approve(caller.tenantId(), caseId, actor, note, read, Correlation.current()), sla));
    }

    @PostMapping("/{caseId}:reject")
    @PreAuthorize(OpsAuth.CHECK)
    ResponseEntity<CaseDto> reject(@PathVariable String caseId, @RequestHeader("Idempotency-Key") String key,
                                   @RequestHeader(value = "If-Match", required = false) String ifMatch, @RequestBody ReasonRequest b,
                                   Authentication auth) {
        if (b == null || isBlank(b.reason())) {
            throw ProblemException.validation("reason", "a reason is required");
        }
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        Long read = readVersion(ifMatch);
        return OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "rejectRepairCase", key,
                "reject|" + caseId + "|" + actor.id() + "|" + b.reason() + asRead(read),
                200, CaseDto.class, () -> CaseDto.of(repair.reject(caller.tenantId(), caseId, actor, b.reason(), read, Correlation.current()), sla)));
    }

    /** The version of the case the checker read. Optional here: a caller that sends none decides the case as it is. */
    private static Long readVersion(String ifMatch) {
        return ifMatch == null ? null : (Long) BlockVersion.parse(ifMatch);
    }

    /** Part of the request a key stands for, and only when sent, so a call without it keeps the fingerprint it always had. */
    private static String asRead(Long version) {
        return version == null ? "" : "|v" + version;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
