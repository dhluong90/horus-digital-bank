package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.payments.adapter.in.web.Dtos.BillerDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BillerListDto;
import com.horus.bap.payments.application.port.in.BillerUseCase;
import com.horus.bap.payments.domain.model.BillerStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import com.horus.bap.payments.adapter.in.web.Dtos.BillerFiguresDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BillerReferenceDto;
import com.horus.bap.commons.web.ProblemException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Registered billers and their ONUS or FAST settlement configuration (W14). */
@RestController
@RequestMapping("/api/v1/billers")
class BillerController {

    private final BillerUseCase billers;

    BillerController(BillerUseCase billers) {
        this.billers = billers;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    BillerListDto list(@RequestParam(required = false) BillerStatus status) {
        String tenantId = Caller.current().tenantId();
        return new BillerListDto(
            billers.list(tenantId, status).stream().map(BillerDto::of).toList()
        );
    }

    @GetMapping("/{billerCode}")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    BillerDto get(@PathVariable String billerCode) {
        String tenantId = Caller.current().tenantId();
        return BillerDto.of(billers.get(tenantId, billerCode));
    }

    /** Format and check digit only. The biller is never asked whether the account exists, so the answer cannot be used to find accounts. */
    @PostMapping("/{billerCode}:check-reference")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    ResponseEntity<Void> checkReference(@PathVariable String billerCode, @RequestBody BillerReferenceDto body) {
        billers.checkReference(Caller.current().tenantId(), billerCode, reference(body));
        return ResponseEntity.noContent().build();
    }

    /**
     * The card or loan figures for the customer the calling service acts for. 204 when there is nothing to show (a utility, a reference
     * that is not this customer's, a processor that returns nothing): the payment itself is not affected.
     */
    @PostMapping("/{billerCode}:read-figures")
    @PreAuthorize("hasAuthority('SCOPE_svc:payments.read')")
    ResponseEntity<BillerFiguresDto> readFigures(@PathVariable String billerCode, @RequestBody BillerReferenceDto body) {
        Caller caller = Caller.current();
        return billers.figures(caller.tenantId(), caller.requireCustomer(), billerCode, reference(body))
            .map(f -> ResponseEntity.ok(BillerFiguresDto.of(f)))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    private static String reference(BillerReferenceDto body) {
        if (body == null || body.reference() == null || body.reference().isBlank() || body.reference().length() > 35) {
            throw ProblemException.validation("reference", "is required, at most 35 characters");
        }
        return body.reference();
    }
}
