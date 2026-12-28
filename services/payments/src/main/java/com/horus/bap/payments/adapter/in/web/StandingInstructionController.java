package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.OrderV2Dtos.MoneyV2;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.StandingInstructionUseCase;
import com.horus.bap.payments.application.service.MaskedPayees;
import com.horus.bap.payments.domain.model.v2.StandingInstruction;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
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
 * Standing instructions (api/openapi.yaml, standing-instructions). Called by the Process layer and the channel BFF with a service
 * token; {@code partyId} says which customer they act for, and an instruction of another customer is a 404 (#312).
 */
@RestController
@RequestMapping("/api/v1/standing-instructions")
class StandingInstructionController {

    private static final String WRITE = CustomerAccess.WRITE;
    private static final String READ = CustomerAccess.READ;
    private static final Pattern ID = Pattern.compile("^sti_[0-9A-Z]{26}$");
    private static final Pattern REASON = Pattern.compile("^[A-Z][A-Z_]{1,63}$");

    record ActorV1(String partyId) {
    }

    /** @param occurrence the payment the customer saw as the next one (#740); left out, whichever is next is skipped */
    record SkipV1(String partyId, Integer occurrence) {
    }

    /** @param stepUpToken one-time token, spent and never stored; sent only when the server asked for step-up (422 STEP_UP_REQUIRED) */
    record ChangeAmountV1(String partyId, MoneyV2 amount, String stepUpToken) {
    }

    record MissedV1(String partyId, String reason) {
    }

    /** The bill reference in clear, for the Process layer only, on the day an occurrence starts. */
    record BillReferenceDto(String billReference) {
    }

    record RecurrenceDto(String frequency, int interval, Integer count, LocalDate endDate, String businessDayRule) {
    }

    record StandingInstructionDto(String instructionId, String partyId, String paymentType, String status,
                                  Map<String, String> debtorAccount, MoneyV2 amount, Map<String, Object> creditor, String remittance,
                                  RecurrenceDto recurrence, LocalDate firstDate, int nextOccurrence, LocalDate nextRun,
                                  Instant createdAt, Instant updatedAt, LastDueDto lastDue, String payeeName,
                                  Integer cancelledOccurrence) {
        static StandingInstructionDto of(StandingInstruction s, LastDueDto lastDue, String payeeName) {
            var r = s.recurrence();
            return new StandingInstructionDto(s.instructionId(), s.partyId(), s.paymentType(), s.status().name(),
                    Map.of("accountId", s.debtorAccountId()), MoneyV2.of(s.amount()), OrderV2Dtos.visible(s.creditor()), s.remittance(),
                    new RecurrenceDto(r.frequency().name(), r.interval(), r.count(), r.endDate(), r.rule().name()), s.firstDate(),
                    s.nextOccurrence(), s.nextRun(), s.createdAt(), s.updatedAt(), lastDue, payeeName, null);
        }

        StandingInstructionDto cancelled(Integer occurrence) {
            return new StandingInstructionDto(instructionId, partyId, paymentType, status, debtorAccount, amount, creditor, remittance,
                    recurrence, firstDate, nextOccurrence, nextRun, createdAt, updatedAt, lastDue, payeeName, occurrence);
        }
    }

    /** The payment announced last, or the one asked for by number (#732); only on the read of one plan. */
    record LastDueDto(int occurrence, LocalDate executionDate, boolean payable, boolean approvalMissing) {
    }

    record StandingInstructionListDto(List<StandingInstructionDto> data) {
    }

    private final StandingInstructionUseCase instructions;
    private final OrderV2UseCase orders;
    private final MaskedPayees payees;
    private final IdempotentExecutor idempotent;

    StandingInstructionController(StandingInstructionUseCase instructions, OrderV2UseCase orders, MaskedPayees payees,
                                  IdempotentExecutor idempotent) {
        this.instructions = instructions;
        this.orders = orders;
        this.payees = payees;
        this.idempotent = idempotent;
    }

    /** The payee of each plan as the customer confirmed it with the first payment, by plan id. A plan without a stored name is left out. */
    private Map<String, String> payeeNames(String tenantId, List<StandingInstruction> plans) {
        Map<String, String> first = orders.firstPayments(tenantId, plans.stream().map(StandingInstruction::instructionId).toList());
        Map<String, String> names = payees.asConfirmed(tenantId, List.copyOf(first.values()));
        first.values().retainAll(names.keySet());
        first.replaceAll((plan, paymentId) -> names.get(paymentId));
        return first;
    }

    private StandingInstructionDto named(StandingInstruction plan) {
        return named(plan, null);
    }

    private StandingInstructionDto named(StandingInstructionUseCase.Changed change) {
        return named(change.plan()).cancelled(change.cancelledOccurrence());
    }

    private StandingInstructionDto named(StandingInstruction plan, LastDueDto lastDue) {
        StandingInstruction shown = instructions.asShown(plan.tenantId(), List.of(plan)).getFirst();
        return StandingInstructionDto.of(shown, lastDue, payeeNames(plan.tenantId(), List.of(plan)).get(plan.instructionId()));
    }

    @GetMapping
    @PreAuthorize(READ)
    StandingInstructionListDto list(@RequestParam String partyId, @RequestParam(defaultValue = "20") int limit) {
        if (limit < 1 || limit > 100) {
            throw ProblemException.validation("limit", "must be between 1 and 100");
        }
        CustomerAccess.requireOwnParty(partyId);
        String tenant = Caller.current().tenantId();
        List<StandingInstruction> plans = instructions.asShown(tenant, instructions.list(tenant, partyId, limit));
        Map<String, String> names = payeeNames(tenant, plans);
        return new StandingInstructionListDto(plans.stream().map(p -> StandingInstructionDto.of(p, null, names.get(p.instructionId())))
                .toList());
    }

    @GetMapping("/{instructionId}")
    @PreAuthorize(READ)
    StandingInstructionDto get(@PathVariable String instructionId, @RequestParam String partyId,
                               @RequestParam(required = false) Integer occurrence) {
        CustomerAccess.requireOwnParty(partyId);
        if (occurrence != null && occurrence < 2) {
            throw ProblemException.validation("occurrence", "must be 2 or more");
        }
        StandingInstruction plan = instructions.get(Caller.current().tenantId(), id(instructionId), partyId);
        return named(plan, (occurrence == null ? instructions.lastDue(plan) : instructions.due(plan, occurrence))
                .map(d -> new LastDueDto(d.occurrence(), d.executionDate(), d.payable(), orders.approvalMissing(plan))).orElse(null));
    }

    @PostMapping("/{instructionId}:skip")
    @PreAuthorize(WRITE)
    ResponseEntity<StandingInstructionDto> skip(@PathVariable String instructionId, @RequestHeader("Idempotency-Key") String key,
                                                @RequestBody SkipV1 b) {
        String party = party(b == null ? null : new ActorV1(b.partyId()));
        if (b.occurrence() != null && b.occurrence() < 1) {
            throw ProblemException.validation("occurrence", "must be 1 or more");
        }
        Caller caller = Caller.current();
        String request = "skip|" + instructionId + "|" + party + (b.occurrence() == null ? "" : "|" + b.occurrence());
        return answer(idempotent.execute(caller.tenantId(), "skipStandingInstruction", key, request, 200, StandingInstructionDto.class,
                () -> named(instructions.skip(caller.tenantId(), id(instructionId), party, b.occurrence(), Correlation.current()))));
    }

    @PostMapping("/{instructionId}:stop")
    @PreAuthorize(WRITE)
    ResponseEntity<StandingInstructionDto> stop(@PathVariable String instructionId, @RequestHeader("Idempotency-Key") String key,
                                                @RequestBody ActorV1 b) {
        String party = party(b);
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "stopStandingInstruction", key, "stop|" + instructionId + "|" + party, 200,
                StandingInstructionDto.class,
                () -> named(instructions.stop(caller.tenantId(), id(instructionId), party, Correlation.current()))));
    }

    /** Changes the amount of the payments still to come (D-122). Lowering needs no step-up; raising follows the payment's step-up rule. */
    @PostMapping("/{instructionId}:change-amount")
    @PreAuthorize(WRITE)
    ResponseEntity<StandingInstructionDto> changeAmount(@PathVariable String instructionId, @RequestHeader("Idempotency-Key") String key,
                                                        @RequestBody ChangeAmountV1 b) {
        if (b == null || b.partyId() == null || b.partyId().isBlank() || b.amount() == null || b.amount().currency() == null
                || b.amount().amountMinor() == null || b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount", "partyId and a positive amount are required");
        }
        if (b.stepUpToken() != null && b.stepUpToken().length() > 100) {
            throw ProblemException.validation("stepUpToken", "must be at most 100 characters");
        }
        CustomerAccess.requireOwnParty(b.partyId());
        com.horus.bap.commons.money.Money amount;
        try {
            amount = com.horus.bap.commons.money.Money.ofMinor(b.amount().currency(), b.amount().amountMinor());
        } catch (RuntimeException e) {
            throw ProblemException.validation("amount.currency", "is not a currency");
        }
        Caller caller = Caller.current();
        // The token is spent, never stored: it is not in the fingerprint, so a replay returns the first answer.
        return answer(idempotent.execute(caller.tenantId(), "changeStandingInstructionAmount", key,
                "change-amount|" + instructionId + "|" + b.partyId() + "|" + b.amount().currency() + "|" + b.amount().amountMinor(), 200,
                StandingInstructionDto.class,
                () -> named(instructions.changeAmount(caller.tenantId(), id(instructionId), b.partyId(), amount,
                        b.stepUpToken(), key, Correlation.current()))));
    }

    /** A service that could not start an announced occurrence says so; the customer is told with {@code occurrence-missed.v1}. */
    @PostMapping("/{instructionId}/occurrences/{occurrence}:miss")
    @PreAuthorize("hasAnyAuthority('SCOPE_payments:write', 'SCOPE_svc:payments.write')")
    ResponseEntity<StandingInstructionDto> miss(@PathVariable String instructionId, @PathVariable int occurrence,
                                                @RequestHeader("Idempotency-Key") String key, @RequestBody MissedV1 b) {
        if (b == null || b.partyId() == null || b.partyId().isBlank() || b.reason() == null || !REASON.matcher(b.reason()).matches()) {
            throw ProblemException.validation("reason", "is required: a code of capital letters and underscores");
        }
        if (occurrence < 1) {
            throw ProblemException.validation("occurrence", "must be 1 or more");
        }
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "missStandingInstruction", key,
                "miss|" + instructionId + "|" + occurrence + "|" + b.partyId() + "|" + b.reason(), 200, StandingInstructionDto.class,
                () -> named(instructions.missed(caller.tenantId(), id(instructionId), b.partyId(), occurrence,
                        b.reason(), Correlation.current()))));
    }

    /**
     * The sealed bill reference opened, so the Process layer can start the next occurrence of a bill plan. Only the Process layer's
     * client holds the write scope this needs; the answer is never cached and every read is audited. 404 once the plan stopped.
     */
    @GetMapping("/{instructionId}/bill-reference")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.write')")
    ResponseEntity<BillReferenceDto> billReference(@PathVariable String instructionId, @RequestParam String partyId) {
        return instructions.billReference(Caller.current().tenantId(), id(instructionId), partyId)
                .map(r -> ResponseEntity.ok().header("Cache-Control", "no-store").body(new BillReferenceDto(r)))
                .orElseThrow(() -> ProblemException.notFound("STANDING_INSTRUCTION_NOT_FOUND", "Standing instruction not found."));
    }

    private static String id(String instructionId) {
        if (!ID.matcher(instructionId).matches()) {
            throw ProblemException.notFound("STANDING_INSTRUCTION_NOT_FOUND", "Standing instruction not found.");
        }
        return instructionId;
    }

    private static String party(ActorV1 b) {
        if (b == null || b.partyId() == null || b.partyId().isBlank()) {
            throw ProblemException.validation("partyId", "is required");
        }
        CustomerAccess.requireOwnParty(b.partyId());
        return b.partyId();
    }

    private static ResponseEntity<StandingInstructionDto> answer(Result<StandingInstructionDto> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
