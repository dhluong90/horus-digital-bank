package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OpsDtos.CaseDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.ItemDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.MoneyCaseDto;
import com.horus.bap.payments.adapter.in.web.OpsDtos.Page;
import com.horus.bap.payments.adapter.in.web.OpsDtos.RunDto;
import com.horus.bap.payments.application.port.in.MatchUseCase;
import com.horus.bap.payments.config.OpsAccess;
import com.horus.bap.payments.config.OpsSla;
import com.horus.bap.payments.domain.model.ops.MatchOutcome;
import com.horus.bap.payments.domain.model.ops.OpsActor;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;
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

/** Reconciliation (#330, D-126, D-127): match our orders to the hub's report; a difference becomes work only when a maker takes it. */
@RestController
class MatchController {

    private final MatchUseCase match;
    private final OpsIdempotency outside;
    private final com.horus.bap.commons.web.IdempotentExecutor idempotent;
    private final OpsAccess access;
    private final OpsSla sla;
    private final com.horus.bap.payments.application.service.DailyMatchService daily;

    MatchController(MatchUseCase match, OpsIdempotency outside, com.horus.bap.commons.web.IdempotentExecutor idempotent, OpsAccess access,
                    OpsSla sla, com.horus.bap.payments.application.service.DailyMatchService daily) {
        this.daily = daily;
        this.sla = sla;
        this.match = match;
        this.outside = outside;
        this.idempotent = idempotent;
        this.access = access;
    }

    record RunRequest(String businessDate) {
    }

    record NoteRequest(String note) {
    }

    /** Reads the hub's whole report outside any transaction; the same report gives the run already stored (200), a new one is 201. */
    @PostMapping("/api/v1/ops/match-runs")
    @PreAuthorize(OpsAuth.MAKE_OR_CHECK)
    ResponseEntity<RunDto> run(@RequestHeader("Idempotency-Key") String key, @RequestBody RunRequest b, Authentication auth) {
        LocalDate day = date(b == null ? null : b.businessDate());
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        return outside.outside(caller.tenantId(), "runMatch", key, "run|" + day, 201, RunDto.class,
                () -> RunDto.of(match.run(caller.tenantId(), day, actor).run()));
    }

    @GetMapping("/api/v1/ops/match-runs")
    @PreAuthorize(OpsAuth.READ)
    Page<RunDto> runs(@RequestParam(required = false) String businessDate, @RequestParam(required = false) String cursor,
                      @RequestParam(defaultValue = "0") int limit) {
        return Page.of(match.runs(Caller.current().tenantId(), businessDate == null ? null : date(businessDate), cursor, limit), RunDto::of);
    }

    /** The days the daily timer gave up on and nobody has matched since: the page shows them as "did not run" (#734). */
    @GetMapping("/api/v1/ops/match-days/missed")
    @PreAuthorize(OpsAuth.READ)
    Map<String, Object> missed() {
        return Map.of("data", daily.missed(Caller.current().tenantId()).stream()
                .map(m -> Map.of("businessDate", m.businessDate().toString(), "dueAt", m.dueAt().toString(), "attempts", m.attempts(),
                        "reason", m.reason() == null ? "" : m.reason(), "gaveUpAt", m.at().toString())).toList());
    }

    @GetMapping("/api/v1/ops/match-runs/{runId}")
    @PreAuthorize(OpsAuth.READ)
    RunDto get(@PathVariable String runId) {
        return RunDto.of(match.run(Caller.current().tenantId(), runId));
    }

    @GetMapping("/api/v1/ops/match-runs/{runId}/items")
    @PreAuthorize(OpsAuth.READ)
    Page<ItemDto> items(@PathVariable String runId, @RequestParam(required = false) String outcome,
                        @RequestParam(defaultValue = "false") boolean needsWorkOnly, @RequestParam(required = false) String cursor,
                        @RequestParam(defaultValue = "0") int limit) {
        MatchOutcome o = null;
        if (outcome != null && !outcome.isBlank()) {
            try {
                o = MatchOutcome.valueOf(outcome);
            } catch (IllegalArgumentException e) {
                throw ProblemException.validation("outcome", "outcome must be MATCHED, MISMATCH, HUB_ONLY or OURS_ONLY");
            }
        }
        return Page.of(match.items(Caller.current().tenantId(), runId, o, needsWorkOnly, cursor, limit), ItemDto::of);
    }

    @PostMapping("/api/v1/ops/match-items/{itemId}:open-repair")
    @PreAuthorize(OpsAuth.MAKE)
    ResponseEntity<Map<String, Object>> openRepair(@PathVariable String itemId, @RequestHeader("Idempotency-Key") String key, Authentication auth) {
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        @SuppressWarnings({"unchecked", "rawtypes"})
        ResponseEntity<Map<String, Object>> r = (ResponseEntity) OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "openMatchRepair", key,
                "repair|" + itemId + "|" + actor.id(), 200, Map.class, () -> {
                    MatchUseCase.Linked l = match.openRepair(caller.tenantId(), itemId, actor, Correlation.current());
                    return OpsDtos.linked(ItemDto.of(l.item()), CaseDto.of(l.repairCase(), sla), null);
                }));
        return r;
    }

    @PostMapping("/api/v1/ops/match-items/{itemId}:open-money-case")
    @PreAuthorize(OpsAuth.MAKE)
    ResponseEntity<Map<String, Object>> openMoneyCase(@PathVariable String itemId, @RequestHeader("Idempotency-Key") String key,
                                                      @RequestBody(required = false) NoteRequest b, Authentication auth) {
        Caller caller = Caller.current();
        OpsActor actor = access.actor(auth);
        String note = b == null ? null : b.note();
        @SuppressWarnings({"unchecked", "rawtypes"})
        ResponseEntity<Map<String, Object>> r = (ResponseEntity) OpsIdempotency.answer(idempotent.execute(caller.tenantId(), "openMatchMoneyCase", key,
                "money|" + itemId + "|" + actor.id() + "|" + note, 200, Map.class, () -> {
                    MatchUseCase.Linked l = match.openMoneyCase(caller.tenantId(), itemId, actor, note, Correlation.current());
                    return OpsDtos.linked(ItemDto.of(l.item()), null, MoneyCaseDto.of(l.moneyCase(), sla));
                }));
        return r;
    }

    @GetMapping("/api/v1/money-cases")
    @PreAuthorize(OpsAuth.CASE_READ)
    Page<MoneyCaseDto> moneyCases(@RequestParam(required = false) String cursor, @RequestParam(defaultValue = "0") int limit) {
        return Page.of(match.moneyCases(Caller.current().tenantId(), cursor, limit), m -> MoneyCaseDto.of(m, sla));
    }

    private static LocalDate date(String v) {
        try {
            if (v == null || v.isBlank()) {
                throw ProblemException.validation("businessDate", "businessDate is required");
            }
            return LocalDate.parse(v);
        } catch (DateTimeParseException e) {
            throw ProblemException.validation("businessDate", "businessDate must be a date such as 2026-12-14");
        }
    }
}
