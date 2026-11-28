package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.ledger.adapter.in.web.Dtos.CaptureRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.HoldDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.HoldRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.JournalDto;
import com.horus.bap.ledger.application.port.in.AccountQuery;
import com.horus.bap.ledger.application.port.in.HoldUseCase;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Holds and journals. Called by payment-process with a service token; every POST is idempotent on its key. */
@RestController
@RequestMapping("/api/v1")
class HoldController {

    private final HoldUseCase holds;
    private final AccountQuery query;
    private final IdempotentExecutor idempotent;

    HoldController(HoldUseCase holds, AccountQuery query, IdempotentExecutor idempotent) {
        this.holds = holds;
        this.query = query;
        this.idempotent = idempotent;
    }

    @PostMapping("/holds")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<HoldDto> place(@RequestHeader("Idempotency-Key") String key, @RequestBody HoldRequest body) {
        if (body == null || body.paymentId() == null || body.accountId() == null || body.amount() == null) {
            throw ProblemException.validation("body", "paymentId, accountId and amount are required");
        }
        if (body.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount.amountMinor", "must be greater than zero");
        }
        Caller caller = Caller.current();
        String text = "place|" + body.paymentId() + "|" + body.accountId() + "|" + body.amount().currency() + "|" + body.amount().amountMinor();
        return answer(idempotent.execute(caller.tenantId(), "placeHold", key, text, 201, HoldDto.class,
                () -> HoldDto.of(holds.place(new HoldUseCase.PlaceHold(caller.tenantId(), key, body.paymentId(), body.accountId(),
                        body.amount().toMoney(), Correlation.current())))));
    }

    @PostMapping("/holds/{holdId}:capture")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<JournalDto> capture(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody CaptureRequest body) {
        if (body == null || body.creditAccountId() == null) {
            throw ProblemException.validation("creditAccountId", "is required");
        }
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "captureHold", key, "capture|" + holdId + "|" + body.creditAccountId(), 200,
                JournalDto.class, () -> JournalDto.of(holds.capture(new HoldUseCase.CaptureHold(caller.tenantId(), key, holdId,
                        body.creditAccountId(), Correlation.current())))));
    }

    @PostMapping("/holds/{holdId}:release")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<HoldDto> release(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "releaseHold", key, "release|" + holdId, 200, HoldDto.class,
                () -> HoldDto.of(holds.release(new HoldUseCase.ReleaseHold(caller.tenantId(), key, holdId, Correlation.current())))));
    }

    @GetMapping("/journals/{journalId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    JournalDto journal(@PathVariable String journalId) {
        return JournalDto.of(query.journal(Caller.current().tenantId(), journalId));
    }

    private static <T> ResponseEntity<T> answer(Result<T> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
