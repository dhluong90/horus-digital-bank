package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.payments.application.port.in.ScreeningExemptionUseCase;
import com.horus.bap.payments.application.port.in.ScreeningExemptionUseCase.Record;
import com.horus.bap.payments.domain.model.ScreeningExemption;
import java.time.Instant;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Records that an own-account payment skipped name screening (#309, D-110). Called by payment-process with {@code svc:payments.write}. */
@RestController
@RequestMapping("/api/v1/screening-exemptions")
class ScreeningExemptionController {

    private static final String PROCESS = "hasAuthority('SCOPE_svc:payments.write')";
    private static final int MAX_PRODUCTS = 50;

    private final ScreeningExemptionUseCase exemptions;
    private final IdempotentExecutor idempotent;

    ScreeningExemptionController(ScreeningExemptionUseCase exemptions, IdempotentExecutor idempotent) {
        this.exemptions = exemptions;
        this.idempotent = idempotent;
    }

    record RecordRequest(String paymentId, String customerId, String debtorAccountId, String creditorAccountId, String ruleId,
                         List<String> ownAccountProducts) {
    }

    record ExemptionState(String paymentId, String screening, String customerId, String debtorAccountId, String creditorAccountId,
                          String ruleId, List<String> ownAccountProducts, Instant recordedAt) {
        static ExemptionState of(ScreeningExemption e) {
            return new ExemptionState(e.paymentId(), e.screening(), e.customerId(), e.debtorAccountId(), e.creditorAccountId(), e.ruleId(),
                    e.ownAccountProducts(), e.recordedAt());
        }
    }

    @PostMapping
    @PreAuthorize(PROCESS)
    ResponseEntity<ExemptionState> record(@RequestHeader("Idempotency-Key") String key, @RequestBody RecordRequest b) {
        require(b == null ? null : b.paymentId(), "paymentId");
        require(b.customerId(), "customerId");
        require(b.debtorAccountId(), "debtorAccountId");
        require(b.creditorAccountId(), "creditorAccountId");
        require(b.ruleId(), "ruleId");
        if (b.ownAccountProducts() == null || b.ownAccountProducts().isEmpty() || b.ownAccountProducts().size() > MAX_PRODUCTS) {
            throw ProblemException.validation("ownAccountProducts", "ownAccountProducts must list 1 to " + MAX_PRODUCTS + " products");
        }
        Caller caller = Caller.current();
        String actor = caller.subject() != null && !caller.subject().isBlank() ? caller.subject() : "unknown";
        String fingerprint = String.join("|", "recordScreeningExemption", b.paymentId(), b.customerId(), b.debtorAccountId(),
                b.creditorAccountId(), b.ruleId(), String.join(",", b.ownAccountProducts()));
        Result<ExemptionState> res = idempotent.execute(caller.tenantId(), "recordScreeningExemption", key, fingerprint, 201,
                ExemptionState.class, () -> ExemptionState.of(exemptions.record(new Record(caller.tenantId(), b.paymentId(), b.customerId(),
                        b.debtorAccountId(), b.creditorAccountId(), b.ruleId(), b.ownAccountProducts(), actor, Correlation.current()))));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(res.status());
        if (res.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(res.body());
    }

    private static void require(String v, String field) {
        if (v == null || v.isBlank()) {
            throw ProblemException.validation(field, field + " is required");
        }
    }
}
