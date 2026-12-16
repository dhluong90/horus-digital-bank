package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MethodDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MethodList;
import com.horus.bap.paymentsbff.application.port.in.MethodsUseCase;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The ways to pay the signed-in customer's bank allows (#191). The tenant is the token's; nothing in the request names it. */
@RestController
@RequestMapping("/v1/payments/methods")
class MethodsController {

    private final MethodsUseCase methods;

    MethodsController(MethodsUseCase methods) {
        this.methods = methods;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<MethodList> list() {
        Caller caller = Caller.current();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new MethodList(methods.methods(caller.tenantId(), caller.requireCustomer()).stream().map(MethodDto::of).toList()));
    }
}
