package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.payments.adapter.in.web.Dtos.BillerDto;
import com.horus.bap.payments.adapter.in.web.Dtos.BillerListDto;
import com.horus.bap.payments.application.port.in.BillerUseCase;
import com.horus.bap.payments.domain.model.BillerStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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
}
