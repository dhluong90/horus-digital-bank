package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.BillerDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.BillerFiguresDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.BillerList;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.BillerReference;
import com.horus.bap.paymentsbff.application.port.in.BillersUseCase;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Billers, including the bank's own card and loan (#310). The customer is the token's; the reference travels in the body, never in the URL. */
@RestController
@RequestMapping("/v1/payments/billers")
class BillersController {

    private final BillersUseCase billers;

    BillersController(BillersUseCase billers) {
        this.billers = billers;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<BillerList> list() {
        Caller caller = Caller.current();
        return ResponseEntity.ok(new BillerList(billers.list(caller.tenantId(), caller.requireCustomer()).stream().map(BillerDto::of).toList()));
    }

    @PostMapping("/{billerCode}:check-reference")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<Void> checkReference(@PathVariable String billerCode, @RequestBody BillerReference b) {
        requireReference(b);
        Caller caller = Caller.current();
        billers.checkReference(caller.tenantId(), caller.requireCustomer(), billerCode, b.reference());
        return ResponseEntity.noContent().build();
    }

    /** 204 when the processor returned nothing for this customer: the app shows no figures and the payment is still allowed. */
    @PostMapping("/{billerCode}:read-figures")
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<BillerFiguresDto> readFigures(@PathVariable String billerCode, @RequestBody BillerReference b) {
        requireReference(b);
        Caller caller = Caller.current();
        return billers.figures(caller.tenantId(), caller.requireCustomer(), billerCode, b.reference())
                .map(f -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(BillerFiguresDto.of(f)))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    private static void requireReference(BillerReference b) {
        if (b == null || b.reference() == null || b.reference().isBlank() || b.reference().length() > 35) {
            throw ProblemException.validation("reference", "send the reference, 1 to 35 characters");
        }
    }
}
