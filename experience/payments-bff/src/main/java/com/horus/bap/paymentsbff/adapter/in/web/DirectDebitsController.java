package com.horus.bap.paymentsbff.adapter.in.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.application.port.in.DirectDebitsUseCase;
import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway.Done;
import com.horus.bap.paymentsbff.domain.model.DirectDebit;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Amount;
import java.time.Instant;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GIRO direct debits (#313, #314): see the requests and the direct debits held at the bank, approve or reject a request, change
 * the limit and cancel. The customer is the token's; no body names one, and another customer's id answers 404 as an unknown one does.
 * Approving, raising the limit and cancelling carry the customer's step-up token; lowering the limit and rejecting do not (D-112).
 */
@RestController
@RequestMapping("/v1/payments/direct-debits")
class DirectDebitsController {

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");
    private static final Pattern CURRENCY = Pattern.compile("^[A-Z]{3}$");
    private static final int MAX_TOKEN = 100;

    private final DirectDebitsUseCase directDebits;

    DirectDebitsController(DirectDebitsUseCase directDebits) {
        this.directDebits = directDebits;
    }

    record LimitRequest(Amount perDebitLimit, String stepUpToken) {
    }

    record CancelRequest(String stepUpToken) {
    }

    record DirectDebitList(List<DirectDebitDto> directDebits) {
    }

    /** The wire shape: a value the bank did not give is absent, not null. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DebitDto(String debitId, Amount amount, String outcome, String reasonCode, boolean disputeClaim, Instant advisedAt) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record DirectDebitDto(String mandateId, String status, String accountId, String billerId, String billerName, String billerReference,
                          Amount requestedLimit, Amount perDebitLimit, Instant requestedAt, Instant requestExpiresAt, Instant decidedAt,
                          String endedBy, boolean suspended, boolean cancelling, List<DebitDto> recentDebits) {
        static DirectDebitDto of(DirectDebit d) {
            return new DirectDebitDto(d.mandateId(), d.status(), d.accountId(), d.billerId(), d.billerName(), d.billerReference(),
                    d.requestedLimit(), d.perDebitLimit(), d.requestedAt(), d.requestExpiresAt(), d.decidedAt(), d.endedBy(), d.suspended(),
                    d.cancelling(), d.recentDebits().stream().map(x -> new DebitDto(x.debitId(), x.amount(), x.outcome(), x.reasonCode(),
                            x.disputeClaim(), x.advisedAt())).toList());
        }
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    DirectDebitList list() {
        Caller caller = Caller.current();
        return new DirectDebitList(directDebits.list(caller.tenantId(), caller.requireCustomer()).stream().map(DirectDebitDto::of).toList());
    }

    @GetMapping("/{mandateId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    DirectDebitDto get(@PathVariable String mandateId) {
        Caller caller = Caller.current();
        return DirectDebitDto.of(directDebits.get(caller.tenantId(), caller.requireCustomer(), id(mandateId)));
    }

    @PostMapping("/{mandateId}:approve")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<DirectDebitDto> approve(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key, @RequestBody LimitRequest b) {
        Amount limit = limit(b);
        String token = token(b.stepUpToken(), true);
        Caller caller = Caller.current();
        return answer(directDebits.approve(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), limit, token));
    }

    @PostMapping("/{mandateId}:reject")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<DirectDebitDto> reject(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return answer(directDebits.reject(caller.tenantId(), caller.requireCustomer(), key, id(mandateId)));
    }

    @PostMapping("/{mandateId}:set-limit")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<DirectDebitDto> setLimit(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key, @RequestBody LimitRequest b) {
        Amount limit = limit(b);
        String token = token(b.stepUpToken(), false);
        Caller caller = Caller.current();
        return answer(directDebits.setLimit(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), limit, token));
    }

    @PostMapping("/{mandateId}:cancel")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<DirectDebitDto> cancel(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key, @RequestBody CancelRequest b) {
        String token = token(b == null ? null : b.stepUpToken(), true);
        Caller caller = Caller.current();
        return answer(directDebits.cancel(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), token));
    }

    private static ResponseEntity<DirectDebitDto> answer(Done done) {
        DirectDebitDto body = DirectDebitDto.of(done.directDebit());
        return done.replayed() ? ResponseEntity.ok().header("Idempotency-Replayed", "true").body(body) : ResponseEntity.ok(body);
    }

    private static Amount limit(LimitRequest b) {
        if (b == null || b.perDebitLimit() == null || b.perDebitLimit().currency() == null
                || !CURRENCY.matcher(b.perDebitLimit().currency()).matches() || b.perDebitLimit().amountMinor() < 1) {
            throw ProblemException.validation("perDebitLimit", "needs a three-letter currency and amountMinor of at least 1");
        }
        return b.perDebitLimit();
    }

    private static String token(String token, boolean required) {
        if (token == null || token.isBlank()) {
            if (required) {
                throw ProblemException.validation("stepUpToken", "is required");
            }
            return null;
        }
        if (token.length() > MAX_TOKEN) {
            throw ProblemException.validation("stepUpToken", "must be at most " + MAX_TOKEN + " characters");
        }
        return token;
    }

    private static String id(String mandateId) {
        if (!ID.matcher(mandateId).matches()) {
            throw ProblemException.notFound("MANDATE_NOT_FOUND", "There is no direct debit like this for you.");
        }
        return mandateId;
    }
}
