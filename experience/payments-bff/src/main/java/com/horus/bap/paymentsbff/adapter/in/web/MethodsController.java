package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MethodDto;
import com.horus.bap.paymentsbff.adapter.in.web.Dtos.MethodList;
import com.horus.bap.paymentsbff.application.port.in.MethodsUseCase;
import com.horus.bap.paymentsbff.config.MethodsProperties;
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
    private final MethodsProperties settings;

    MethodsController(MethodsUseCase methods, MethodsProperties settings) {
        this.methods = methods;
        this.settings = settings;
    }

    @GetMapping
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    ResponseEntity<MethodList> list() {
        Caller caller = Caller.current();
        var data = methods.methods(caller.tenantId(), caller.requireCustomer()).stream().map(m -> new MethodDto(m.type(), m.available(),
                settings.names().get(m.type()), settings.proxyTypes().contains(m.type()) ? MethodsProperties.PAID_LIKE_PAYNOW : null,
                settings.proxyMethods().get(m.type()))).toList();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new MethodList(data, settings.directDebits()));
    }
}
