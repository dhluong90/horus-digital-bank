package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.paymentsbff.application.port.in.ScheduledPaymentsUseCase;
import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import tools.jackson.databind.JsonNode;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Scheduled and repeating payments (#311, #312). The tenant and the customer are the session's; no body or path names one. A payment of
 * another customer, and one that is not waiting, answer as payments does: the app sees a fixed text and nothing about the cause.
 */
@RestController
class ScheduledPaymentsController {

    private static final Pattern PAYMENT_ID = Pattern.compile("^pmt_[0-9A-Za-z_-]{20,64}$");
    private static final Pattern INSTRUCTION_ID = Pattern.compile("^sti_[0-9A-Z]{26}$");

    private final ScheduledPaymentsUseCase scheduled;

    ScheduledPaymentsController(ScheduledPaymentsUseCase scheduled) {
        this.scheduled = scheduled;
    }

    /** @param occurrence the payment the customer saw as the next one; left out, whichever is next is skipped */
    record Skip(Integer occurrence) {
    }

    /** @param stepUpToken one-time token, needed when the new amount is higher; payments answers {@code 422 STEP_UP_REQUIRED} without it */
    record AmountChange(MoneyDto amount, String stepUpToken) {
    }

    @GetMapping("/v1/payments/scheduled")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<JsonNode> scheduledList(@RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        if (limit != null && (limit < 1 || limit > 100) || cursor != null && cursor.length() > 256) {
            throw ProblemException.validation("limit", "limit is 1 to 100; cursor is at most 256 characters");
        }
        Caller caller = Caller.current();
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(scheduled.scheduledOneOffs(caller.tenantId(), caller.requireCustomer(), cursor, limit));
    }

    @PostMapping("/v1/payments/standing-instructions/{instructionId}:change-amount")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    PlanDto changeAmount(@RequestHeader("Idempotency-Key") String key, @PathVariable String instructionId, @RequestBody AmountChange b) {
        if (b == null || b.amount() == null || b.amount().currency() == null || b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount", "is required and positive");
        }
        if (b.stepUpToken() != null && b.stepUpToken().length() > 100) {
            throw ProblemException.validation("stepUpToken", "is at most 100 characters");
        }
        Caller caller = Caller.current();
        com.horus.bap.commons.money.Money amount;
        try {
            amount = com.horus.bap.commons.money.Money.ofMinor(b.amount().currency(), b.amount().amountMinor());
        } catch (RuntimeException e) {
            throw ProblemException.validation("amount.currency", "is not a currency");
        }
        return PlanDto.of(scheduled.changeAmount(caller.tenantId(), caller.requireCustomer(), key, checked(instructionId), amount,
                b.stepUpToken()));
    }

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record PlanDto(String instructionId, String status, String paymentType, String fromAccountId, MoneyDto amount, String payeeLabel,
                   String payeeName, String reference, String frequency, int interval, Integer count, LocalDate endDate, int nextOccurrence, LocalDate nextRun,
                   Integer cancelledOccurrence) {
        static PlanDto of(StandingInstruction s) {
            return new PlanDto(s.instructionId(), s.status(), s.paymentType(), s.debtorAccountId(), MoneyDto.of(s.amount()), s.payeeLabel(),
                    s.payeeName(), s.remittance(), s.frequency(), s.interval(), s.count(), s.endDate(), s.nextOccurrence(), s.nextRun(),
                    s.cancelledOccurrence());
        }
    }

    record PlanList(List<PlanDto> data) {
    }

    @PostMapping("/v1/payments/{paymentId}:cancel")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<Void> cancel(@RequestHeader("Idempotency-Key") String key, @PathVariable String paymentId) {
        if (!PAYMENT_ID.matcher(paymentId).matches()) {
            throw ProblemException.validation("paymentId", "is not a payment id");
        }
        Caller caller = Caller.current();
        scheduled.cancel(caller.tenantId(), caller.requireCustomer(), key, paymentId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/v1/payments/standing-instructions")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    PlanList list() {
        Caller caller = Caller.current();
        return new PlanList(scheduled.list(caller.tenantId(), caller.requireCustomer()).stream().map(PlanDto::of).toList());
    }

    @PostMapping("/v1/payments/standing-instructions/{instructionId}:skip")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    PlanDto skip(@RequestHeader("Idempotency-Key") String key, @PathVariable String instructionId,
                 @RequestBody(required = false) Skip b) {
        Integer occurrence = b == null ? null : b.occurrence();
        if (occurrence != null && occurrence < 1) {
            throw ProblemException.validation("occurrence", "is 1 or more");
        }
        Caller caller = Caller.current();
        return PlanDto.of(scheduled.skip(caller.tenantId(), caller.requireCustomer(), key, checked(instructionId), occurrence));
    }

    @PostMapping("/v1/payments/standing-instructions/{instructionId}:stop")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    PlanDto stop(@RequestHeader("Idempotency-Key") String key, @PathVariable String instructionId) {
        Caller caller = Caller.current();
        return PlanDto.of(scheduled.stop(caller.tenantId(), caller.requireCustomer(), key, checked(instructionId)));
    }

    private static String checked(String instructionId) {
        if (!INSTRUCTION_ID.matcher(instructionId).matches()) {
            throw ProblemException.validation("instructionId", "is not a repeating payment id");
        }
        return instructionId;
    }
}
