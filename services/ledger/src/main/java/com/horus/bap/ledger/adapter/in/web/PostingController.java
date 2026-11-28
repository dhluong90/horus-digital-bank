package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.ledger.adapter.in.web.Dtos.JournalDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.PostingRequest;
import com.horus.bap.ledger.adapter.in.web.Dtos.PostingSchemeDto;
import com.horus.bap.ledger.adapter.in.web.Dtos.PostingSchemeList;
import com.horus.bap.ledger.adapter.in.web.Dtos.PostingSchemeRequest;
import com.horus.bap.ledger.application.port.in.HoldUseCase;
import com.horus.bap.ledger.application.port.in.PostingSchemeUseCase;
import com.horus.bap.ledger.application.port.in.PostingSchemeUseCase.ConfigurePostingScheme;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Scheme-driven postings and per-tenant GL mapping lookup/configuration (W45). */
@RestController
@RequestMapping("/api/v1")
class PostingController {

    private final HoldUseCase holds;
    private final PostingSchemeUseCase schemes;
    private final IdempotentExecutor idempotent;

    PostingController(HoldUseCase holds, PostingSchemeUseCase schemes, IdempotentExecutor idempotent) {
        this.holds = holds;
        this.schemes = schemes;
        this.idempotent = idempotent;
    }

    @PostMapping("/postings")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<JournalDto> post(@RequestHeader("Idempotency-Key") String key, @RequestBody PostingRequest body) {
        if (body == null || body.paymentId() == null || body.paymentId().isBlank()) {
            throw ProblemException.validation("paymentId", "is required");
        }
        String scheme = (body.postingScheme() == null || body.postingScheme().isBlank())
                ? "ONUS_TRANSFER"
                : body.postingScheme();
        if (body.holdId() == null && (body.amount() == null || body.amount().amountMinor() <= 0)) {
            throw ProblemException.validation("amount", "positive amount is required when holdId is absent");
        }
        Caller caller = Caller.current();
        String fingerprint = "post|" + body.paymentId() + "|" + body.holdId() + "|" + scheme + "|"
                + body.debitAccountId() + "|" + body.creditAccountId() + "|"
                + (body.amount() == null ? "" : body.amount().currency() + ":" + body.amount().amountMinor());
        return answer(idempotent.execute(caller.tenantId(), "postJournal", key, fingerprint, 201, JournalDto.class,
                () -> JournalDto.of(holds.post(new HoldUseCase.PostJournal(
                        caller.tenantId(), key, body.paymentId(), body.holdId(), scheme,
                        body.debitAccountId(), body.creditAccountId(),
                        body.amount() == null ? null : body.amount().toMoney(),
                        Correlation.current())))));
    }

    @GetMapping("/posting-schemes")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.read')")
    PostingSchemeList listSchemes() {
        return new PostingSchemeList(schemes.schemesOf(Caller.current().tenantId()).stream().map(PostingSchemeDto::of).toList());
    }

    @PostMapping("/posting-schemes")
    @PreAuthorize("hasAuthority('SCOPE_svc:ledger.write')")
    ResponseEntity<PostingSchemeDto> configureScheme(@RequestHeader("Idempotency-Key") String key,
                                                     @RequestBody PostingSchemeRequest body) {
        if (body == null || body.scheme() == null || body.scheme().isBlank()
                || body.debitGlCode() == null || body.debitGlCode().isBlank()
                || body.creditGlCode() == null || body.creditGlCode().isBlank()) {
            throw ProblemException.validation("body", "scheme, debitGlCode and creditGlCode are required");
        }
        Caller caller = Caller.current();
        String fingerprint = "scheme|" + body.scheme() + "|" + body.debitGlCode() + "|" + body.creditGlCode() + "|"
                + body.debitCoreAccountId() + "|" + body.creditCoreAccountId();
        return answer(idempotent.execute(caller.tenantId(), "configurePostingScheme", key, fingerprint, 200,
                PostingSchemeDto.class, () -> PostingSchemeDto.of(schemes.configure(new ConfigurePostingScheme(
                        caller.tenantId(), body.scheme(), body.debitGlCode(), body.creditGlCode(),
                        body.debitCoreAccountId(), body.creditCoreAccountId())))));
    }

    private static <T> ResponseEntity<T> answer(Result<T> result) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(result.status());
        if (result.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(result.body());
    }
}
