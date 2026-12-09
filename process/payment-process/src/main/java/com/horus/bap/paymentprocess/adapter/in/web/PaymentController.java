package com.horus.bap.paymentprocess.adapter.in.web;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.IdempotentExecutor.Result;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.Accepted;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.CaseDto;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.CreditorAccount;
import com.horus.bap.paymentprocess.adapter.in.web.Dtos.PaymentCommand;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.OtherBankAccount;
import com.horus.bap.paymentprocess.application.port.in.PaymentUseCase.StartPayment;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Starts a payment and reads its case. The tenant and the customer come from the token only. */
@RestController
@RequestMapping("/process/v1/payments")
class PaymentController {

    private final PaymentUseCase payments;
    private final IdempotentExecutor idempotent;

    PaymentController(PaymentUseCase payments, IdempotentExecutor idempotent) {
        this.payments = payments;
        this.idempotent = idempotent;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.start')")
    ResponseEntity<Accepted> start(@RequestHeader("Idempotency-Key") String key, @RequestBody PaymentCommand b) {
        if (b == null || b.paymentType() == null || b.debtorAccountId() == null || b.instructedAmount() == null
                || b.instructedAmount().currency() == null) {
            throw ProblemException.validation("body", "paymentType, debtorAccountId and instructedAmount are required");
        }
        if (b.instructedAmount().amountMinor() <= 0) {
            throw ProblemException.validation("instructedAmount.amountMinor", "must be greater than zero");
        }
        Caller caller = Caller.current();
        String customer = caller.requireCustomer();
        String remittance = b.remittanceInformation() == null ? null : b.remittanceInformation().unstructured();
        CreditorAccount to = b.creditorAccount();
        OtherBankAccount creditorAccount = to == null ? null : new OtherBankAccount(to.accountNumber(), to.bankCode(), to.name());
        // The request fingerprint of the idempotency key; an own-account body keeps its earlier form so stored keys still match.
        String text = String.join("|", b.paymentType(), b.debtorAccountId(), String.valueOf(b.creditorAccountId()),
                b.instructedAmount().currency(), String.valueOf(b.instructedAmount().amountMinor()), String.valueOf(remittance),
                String.valueOf(b.endToEndId()));
        if (to != null) {
            text = String.join("|", text, String.valueOf(to.accountNumber()), String.valueOf(to.bankCode()), String.valueOf(to.name()));
        }
        Result<Accepted> r = idempotent.execute(caller.tenantId(), "startPayment:" + customer, key, text, 202, Accepted.class,
                () -> Accepted.of(payments.start(new StartPayment(caller.tenantId(), customer, b.paymentType(),
                        b.debtorAccountId(), b.creditorAccountId(), creditorAccount,
                        Money.ofMinor(b.instructedAmount().currency(), b.instructedAmount().amountMinor()), remittance, b.endToEndId()))));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(r.status())
                .header("Location", "/process/v1/payments/" + r.body().paymentId());
        if (r.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(r.body());
    }

    @GetMapping("/{paymentId}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payment.read')")
    CaseDto get(@PathVariable String paymentId) {
        Caller caller = Caller.current();
        return CaseDto.of(payments.get(caller.tenantId(), caller.customerId(), paymentId));
    }
}
