package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.Idempotency;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.adapter.in.web.Dtos.MoneyDto;
import com.horus.bap.payments.application.port.in.MandateUseCase;
import com.horus.bap.payments.application.port.in.MandateUseCase.View;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.MandateDebit;
import java.time.Instant;
import java.util.List;
import java.util.function.Supplier;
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
import tools.jackson.databind.ObjectMapper;

/**
 * The customer's GIRO direct debits (#313, #314). Called by {@code payments-bff} with its service token for the customer in
 * {@code X-Customer-Id}; the customer is never in a body, and another customer's mandate id answers the same 404 as an unknown one.
 * A write claims its idempotency key first, calls the hub outside any transaction and stores the answer only after the effect.
 */
@RestController
@RequestMapping("/api/v1/mandates")
class MandateController {

    // The BFF acting for a customer: a customer scope, or the service scope together with on-behalf (as RecallController).
    private static final String WRITE = "hasAuthority('SCOPE_svc:payments.customer.write')"
            + " or (hasAuthority('SCOPE_svc:payments.write') and hasAuthority('SCOPE_svc:on-behalf'))";
    private static final String READ = "hasAuthority('SCOPE_svc:payments.customer.read')"
            + " or (hasAuthority('SCOPE_svc:payments.read') and hasAuthority('SCOPE_svc:on-behalf'))";
    private static final int MAX_TOKEN = 100;
    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    private final MandateUseCase mandates;
    private final Idempotency idempotency;
    private final ObjectMapper json;

    MandateController(MandateUseCase mandates, Idempotency idempotency, ObjectMapper json) {
        this.mandates = mandates;
        this.idempotency = idempotency;
        this.json = json;
    }

    record LimitRequest(MoneyDto perDebitLimit, String stepUpToken) {
    }

    record CancelRequest(String stepUpToken) {
    }

    record DebitDto(String debitId, MoneyDto amount, String outcome, String reasonCode, boolean disputeClaim, Instant advisedAt) {
        static DebitDto of(MandateDebit d) {
            return new DebitDto(d.debitId(), MoneyDto.of(d.amount()), d.outcome(), d.reasonCode(), d.disputeClaim(), d.advisedAt());
        }
    }

    record MandateDto(String mandateId, String status, String accountId, String billerId, String billerName, String billerReference,
                      MoneyDto requestedLimit, MoneyDto perDebitLimit, Instant requestedAt, Instant requestExpiresAt, Instant decidedAt,
                      String endedBy, boolean suspended, boolean cancelling, List<DebitDto> recentDebits) {
        static MandateDto of(View v) {
            Mandate m = v.mandate();
            return new MandateDto(m.mandateId(), m.status().name(), m.accountId(), m.billerId(), m.billerName(), m.billerReference(),
                    MoneyDto.of(m.requestedLimit()), m.perDebitLimit() == null ? null : MoneyDto.of(m.perDebitLimit()), m.requestedAt(),
                    m.requestExpiresAt(), m.decidedAt(), m.endedBy(), m.suspended(), v.cancelling(),
                    v.recentDebits().stream().map(DebitDto::of).toList());
        }
    }

    record MandateList(List<MandateDto> mandates) {
    }

    @GetMapping
    @PreAuthorize(READ)
    MandateList list() {
        Caller caller = Caller.current();
        return new MandateList(mandates.list(caller.tenantId(), caller.requireCustomer()).stream().map(MandateDto::of).toList());
    }

    @GetMapping("/{mandateId}")
    @PreAuthorize(READ)
    MandateDto get(@PathVariable String mandateId) {
        Caller caller = Caller.current();
        return MandateDto.of(mandates.get(caller.tenantId(), caller.requireCustomer(), id(mandateId)));
    }

    @PostMapping("/{mandateId}:approve")
    @PreAuthorize(WRITE)
    ResponseEntity<MandateDto> approve(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                       @RequestBody LimitRequest b) {
        Money limit = limit(b);
        String token = token(b.stepUpToken(), true);
        Caller caller = Caller.current();
        return write(caller, "approveMandate", key, "approve|" + mandateId + "|" + limit + "|" + Idempotency.hash(token),
                () -> mandates.approve(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), limit, token, Correlation.current()));
    }

    @PostMapping("/{mandateId}:reject")
    @PreAuthorize(WRITE)
    ResponseEntity<MandateDto> reject(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key) {
        Caller caller = Caller.current();
        return write(caller, "rejectMandate", key, "reject|" + mandateId,
                () -> mandates.reject(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), Correlation.current()));
    }

    @PostMapping("/{mandateId}:set-limit")
    @PreAuthorize(WRITE)
    ResponseEntity<MandateDto> setLimit(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                        @RequestBody LimitRequest b) {
        Money limit = limit(b);
        String token = token(b.stepUpToken(), false);
        Caller caller = Caller.current();
        return write(caller, "setMandateLimit", key, "limit|" + mandateId + "|" + limit + "|" + (token == null ? "" : Idempotency.hash(token)),
                () -> mandates.setLimit(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), limit, token, Correlation.current()));
    }

    @PostMapping("/{mandateId}:cancel")
    @PreAuthorize(WRITE)
    ResponseEntity<MandateDto> cancel(@PathVariable String mandateId, @RequestHeader("Idempotency-Key") String key,
                                      @RequestBody CancelRequest b) {
        String token = token(b == null ? null : b.stepUpToken(), true);
        Caller caller = Caller.current();
        return write(caller, "cancelMandate", key, "cancel|" + mandateId + "|" + Idempotency.hash(token),
                () -> mandates.cancel(caller.tenantId(), caller.requireCustomer(), key, id(mandateId), token, Correlation.current()));
    }

    private ResponseEntity<MandateDto> write(Caller caller, String operation, String key, String requestText, Supplier<View> call) {
        String tenant = caller.tenantId();
        String customer = caller.requireCustomer();
        // The token is not stored: the fingerprint holds only a SHA-256 of it.
        Idempotency.Claim claim = idempotency.claim(tenant, operation, key, Idempotency.hash(customer + "|" + requestText));
        if (claim.replay()) {
            return ResponseEntity.ok().header("Idempotency-Replayed", "true").body(json.readValue(claim.body(), MandateDto.class));
        }
        MandateDto body;
        try {
            body = MandateDto.of(call.get());
        } catch (RuntimeException e) {
            idempotency.abandon(tenant, operation, key);
            throw e;
        }
        idempotency.complete(tenant, operation, key, 200, json.writeValueAsString(body));
        return ResponseEntity.ok(body);
    }

    private static Money limit(LimitRequest b) {
        if (b == null || b.perDebitLimit() == null || b.perDebitLimit().currency() == null || b.perDebitLimit().amountMinor() < 1
                || !b.perDebitLimit().currency().matches("[A-Z]{3}")) {
            throw ProblemException.validation("perDebitLimit", "needs a three-letter currency and amountMinor of at least 1");
        }
        return Money.ofMinor(b.perDebitLimit().currency(), b.perDebitLimit().amountMinor());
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
