package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PayeeDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.PayeeList;
import com.horus.bap.paymentsbff.application.port.in.PayeesUseCase;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's saved payees. Add, rename and delete are not here yet (#294). */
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
}
