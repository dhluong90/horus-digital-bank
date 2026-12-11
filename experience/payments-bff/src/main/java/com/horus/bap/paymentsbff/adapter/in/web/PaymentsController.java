package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.CreditorAccountDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PaymentAccepted;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PaymentRequest;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.Status;
import com.horus.bap.paymentsbff.application.port.in.PaymentsUseCase;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Creditor;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Start;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Started;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/payments")
class PaymentsController {

    private static final int RETRY_AFTER_SECONDS = 1;

    private final PaymentsUseCase payments;

    PaymentsController(PaymentsUseCase payments) {
        this.payments = payments;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PaymentAccepted> send(@RequestHeader("Idempotency-Key") String key, @RequestBody PaymentRequest b) {
        if (b == null || b.type() == null || b.fromAccountId() == null || b.amount() == null || b.amount().currency() == null) {
            throw ProblemException.validation("body", "type, fromAccountId and amount are required");
        }
        if (b.amount().amountMinor() <= 0) {
            throw ProblemException.validation("amount.amountMinor", "must be greater than zero");
        }
        Creditor creditor = null;
        if ("SG_FAST_ACCOUNT".equals(b.type())) {
            CreditorAccountDto c = b.creditorAccount();
            if (b.toAccountId() != null || c == null || blank(c.accountNumber()) || blank(c.bankCode()) || blank(c.name())) {
                throw ProblemException.validation("creditorAccount", "send creditorAccount (accountNumber, bankCode, name) and no toAccountId");
            }
            creditor = new Creditor(c.accountNumber(), c.bankCode(), c.name());
        } else {
            if (b.toAccountId() == null || b.creditorAccount() != null) {
                throw ProblemException.validation("toAccountId", "send toAccountId and no creditorAccount");
            }
            if (b.fromAccountId().equals(b.toAccountId())) {
                throw new ProblemException(422, "SAME_ACCOUNT", "Unprocessable", "Choose two different accounts.");
            }
        }
        Caller caller = Caller.current();
        Started s = payments.send(caller.tenantId(), caller.requireCustomer(), key,
                new Start(b.type(), b.fromAccountId(), b.toAccountId(), creditor, Money.ofMinor(b.amount().currency(), b.amount().amountMinor()),
                        b.reference()));
        ResponseEntity.BodyBuilder out = ResponseEntity.accepted().header("Location", "/v1/payments/" + s.paymentId());
        if (s.replay()) {
            out.header("Idempotency-Replayed", "true");
        }
        return out.body(new PaymentAccepted(s.paymentId(), s.status().name()));
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<Status> get(@PathVariable String paymentId) {
        Caller caller = Caller.current();
        PaymentStatus s = payments.status(caller.tenantId(), caller.requireCustomer(), paymentId)
                .orElseThrow(() -> ProblemException.notFound("PAYMENT_NOT_FOUND", "No payment " + paymentId + " for you."));
        ResponseEntity.BodyBuilder out = ResponseEntity.ok();
        if (!s.terminal()) {
            out.header("Retry-After", String.valueOf(RETRY_AFTER_SECONDS));
        }
        return out.body(Status.of(s));
    }
}
