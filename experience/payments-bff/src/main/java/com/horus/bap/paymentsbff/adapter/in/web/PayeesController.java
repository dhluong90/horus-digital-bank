package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PayeeDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PayeeList;
import com.horus.bap.paymentsbff.application.port.in.PayeesUseCase;
import com.horus.bap.paymentsbff.domain.model.Payee;
import com.horus.bap.paymentsbff.application.port.out.PayeeDirectory.NewPayee;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's saved payees. Add, rename and delete each need the customer's step-up: the app sends the one-time token in
 * {@code X-Step-Up-Token}, which is relayed to the customer service for that one call and never logged or kept (#294).
 */
@RestController
@RequestMapping("/v1/payments/payees")
class PayeesController {

    private final PayeesUseCase payees;

    PayeesController(PayeesUseCase payees) {
        this.payees = payees;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<PayeeList> list() {
        Caller caller = Caller.current();
        return ResponseEntity.ok(new PayeeList(payees.list(caller.tenantId(), caller.requireCustomer()).stream().map(PayeeDto::of).toList()));
    }

    @GetMapping("/{payeeId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<PayeeDto> get(@PathVariable String payeeId) {
        Caller caller = Caller.current();
        return ResponseEntity.ok(PayeeDto.of(payees.find(caller.tenantId(), caller.requireCustomer(), payeeId)
                .orElseThrow(() -> ProblemException.notFound("PAYEE_NOT_FOUND", "There is no such payee in your list."))));
    }

    record AddPayeeRequest(String name, String accountNumber, String bankCode, String proxyType, String proxyValue) {
    }

    record RenamePayeeRequest(String name) {
    }

    @PostMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PayeeDto> add(@RequestHeader("Idempotency-Key") String key,
                                 @RequestHeader(value = "X-Step-Up-Token", required = false) String stepUpToken, @RequestBody AddPayeeRequest b) {
        if (b == null || blank(b.name())) {
            throw ProblemException.validation("name", "is required");
        }
        boolean proxy = !blank(b.proxyType());
        if (proxy == !blank(b.accountNumber()) || (proxy && blank(b.proxyValue()))) {
            throw ProblemException.validation("body", "send either accountNumber (with bankCode for another bank) or proxyType with proxyValue");
        }
        Caller caller = Caller.current();
        Payee saved = payees.add(caller.tenantId(), caller.requireCustomer(), key, requireToken(stepUpToken),
                new NewPayee(b.name(), b.accountNumber(), b.bankCode(), b.proxyType(), b.proxyValue()));
        return ResponseEntity.status(201).body(PayeeDto.of(saved));
    }

    @PatchMapping("/{payeeId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PayeeDto> rename(@RequestHeader("Idempotency-Key") String key,
                                    @RequestHeader(value = "X-Step-Up-Token", required = false) String stepUpToken, @PathVariable String payeeId,
                                    @RequestBody RenamePayeeRequest b) {
        if (b == null || blank(b.name())) {
            throw ProblemException.validation("name", "is required");
        }
        Caller caller = Caller.current();
        return ResponseEntity.ok(PayeeDto.of(payees.rename(caller.tenantId(), caller.requireCustomer(), key, requireToken(stepUpToken), payeeId, b.name())));
    }

    @DeleteMapping("/{payeeId}")
    @PreAuthorize("hasAuthority('SCOPE_payments:write')")
    ResponseEntity<PayeeDto> delete(@RequestHeader("Idempotency-Key") String key,
                                    @RequestHeader(value = "X-Step-Up-Token", required = false) String stepUpToken, @PathVariable String payeeId) {
        Caller caller = Caller.current();
        return ResponseEntity.ok(PayeeDto.of(payees.delete(caller.tenantId(), caller.requireCustomer(), key, requireToken(stepUpToken), payeeId)));
    }

    private static String requireToken(String token) {
        if (blank(token)) {
            throw ProblemException.unprocessable("STEP_UP_REQUIRED", "Step-up required", "Confirm it's you first, then repeat the call with the step-up token.");
        }
        return token;
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }
}
