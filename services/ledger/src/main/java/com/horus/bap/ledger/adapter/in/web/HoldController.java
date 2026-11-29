package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.ledger.adapter.in.web.Dtos.CaptureRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.ExtendHoldRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.HoldAuditDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.HoldAuditListDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.HoldDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.HoldRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.JournalDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.ReleaseByKeyDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.ReleaseByKeyRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.ReviewedReleaseRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.SweepExpiredDto;
import com.horus.bap.ledger.application.port.in.AccountQuery;
import com.horus.bap.ledger.application.port.in.HoldUseCase;
import com.horus.bap.ledger.domain.model.HoldType;
import java.util.List;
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
        HoldType holdType = parseHoldType(body.holdType());
        Caller caller = Caller.current();
        String text = "place|" + body.paymentId() + "|" + body.accountId() + "|" + body.amount().currency() + "|"
                + body.amount().amountMinor()
                + (body.expiresAt() == null ? "" : "|" + body.expiresAt())
                + (holdType == HoldType.PAYMENT ? "" : "|" + holdType.name())
                + (body.reason() == null || body.reason().isBlank() ? "" : "|" + body.reason());
        return answer(idempotent.execute(caller.tenantId(), "placeHold", key, text, 201, HoldDto.class,
                () -> HoldDto.of(holds.place(new HoldUseCase.PlaceHold(caller.tenantId(), key, body.paymentId(),
                        body.accountId(), body.amount().toMoney(), body.expiresAt(), holdType, body.reason(),
                        caller.subject(), Correlation.current())))));
    }

    @PostMapping("/holds/{holdId}:capture")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<JournalDto> capture(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody(required = false) CaptureRequest body) {
        String creditAccountId = body == null ? null : body.creditAccountId();
        String scheme = (body == null || body.scheme() == null || body.scheme().isBlank()) ? "ONUS_TRANSFER" : body.scheme();
        if ("ONUS_TRANSFER".equals(scheme) && (creditAccountId == null || creditAccountId.isBlank())) {
            throw ProblemException.validation("creditAccountId", "is required");
        }
        Caller caller = Caller.current();
        String fingerprint = "capture|" + holdId + "|" + creditAccountId + "|" + scheme;
        return answer(idempotent.execute(caller.tenantId(), "captureHold", key, fingerprint, 200,
                JournalDto.class, () -> JournalDto.of(holds.capture(new HoldUseCase.CaptureHold(caller.tenantId(), key, holdId,
                        creditAccountId, scheme, Correlation.current())))));
    }

    @PostMapping("/holds/{holdId}:release")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<HoldDto> release(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "releaseHold", key, "release|" + holdId, 200, HoldDto.class,
                () -> HoldDto.of(holds.release(new HoldUseCase.ReleaseHold(caller.tenantId(), key, holdId, Correlation.current())))));
    }

    @PostMapping("/holds/{holdId}:reviewed-release")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<HoldDto> reviewedRelease(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key,
                                            @RequestBody(required = false) ReviewedReleaseRequest body) {
        if (body == null || body.reason() == null || body.reason().isBlank()) {
            throw ProblemException.validation("reason", "is required");
        }
        Caller caller = Caller.current();
        String fingerprint = "reviewedRelease|" + holdId + "|" + String.valueOf(body.reviewReference()) + "|"
                + body.reason() + "|" + String.valueOf(body.makerActor());
        return answer(idempotent.execute(caller.tenantId(), "reviewedReleaseHold", key, fingerprint, 200, HoldDto.class,
                () -> HoldDto.of(holds.reviewedRelease(new HoldUseCase.ReviewedReleaseHold(
                        caller.tenantId(), key, holdId, body.reviewReference(), body.reason(), body.makerActor(),
                        caller.subject(), Correlation.current())))));
    }

    @PostMapping("/holds/{holdId}:extend")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<HoldDto> extend(@PathVariable String holdId, @RequestHeader("Idempotency-Key") String key,
                                   @RequestBody ExtendHoldRequest body) {
        if (body == null || body.expiresAt() == null) {
            throw ProblemException.validation("expiresAt", "is required");
        }
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "extendHold", key, "extend|" + holdId + "|" + body.expiresAt(),
                200, HoldDto.class, () -> HoldDto.of(holds.extend(new HoldUseCase.ExtendHold(caller.tenantId(), key, holdId,
                        body.expiresAt(), Correlation.current())))));
    }

    @PostMapping("/holds:release-by-key")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<ReleaseByKeyDto> releaseByKey(@RequestHeader("Idempotency-Key") String key,
                                                 @RequestBody ReleaseByKeyRequest body) {
        if (body == null || body.holdKey() == null || body.holdKey().isBlank()) {
            throw ProblemException.validation("holdKey", "is required");
        }
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "releaseHoldByKey", key, "releaseByKey|" + body.holdKey(),
                200, ReleaseByKeyDto.class, () -> ReleaseByKeyDto.of(
                        holds.releaseByKey(new HoldUseCase.ReleaseByKey(caller.tenantId(), key, body.holdKey(), Correlation.current())))));
    }

    @PostMapping("/holds:sweep-expired")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<SweepExpiredDto> sweepExpired(@RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return answer(idempotent.execute(caller.tenantId(), "sweepExpiredHolds", key, "sweep",
                200, SweepExpiredDto.class, () -> {
                    List<String> swept = holds.sweepExpired(caller.tenantId(), Correlation.current());
                    return new SweepExpiredDto(swept.size(), swept);
                }));
    }

    @GetMapping("/holds/{holdId}/audits")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    HoldAuditListDto audits(@PathVariable String holdId) {
        List<HoldAuditDto> entries = holds.holdAudits(Caller.current().tenantId(), holdId).stream()
                .map(HoldAuditDto::of)
                .toList();
        return new HoldAuditListDto(holdId, entries);
    }

    @GetMapping("/journals/{journalId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    JournalDto journal(@PathVariable String journalId) {
        return JournalDto.of(query.journal(Caller.current().tenantId(), journalId));
    }

    private static HoldType parseHoldType(String raw) {
        if (raw == null || raw.isBlank()) {
            return HoldType.PAYMENT;
        }
        try {
            return HoldType.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw ProblemException.validation("holdType", "must be PAYMENT or FREEZE");
        }
    }

    private static <T> ResponseEntity<T> answer(Result<T> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
