package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.payments.application.port.in.PaymentTypesUseCase;
import com.horus.bap.payments.application.port.in.PaymentTypesUseCase.PaymentTypeStatus;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The payment types of the bank profile and whether each is available now (#191). The tenant comes from the token. */
@RestController
@RequestMapping("/api/v2/payment-types")
class PaymentTypeController {

    private final PaymentTypesUseCase types;

    PaymentTypeController(PaymentTypesUseCase types) {
        this.types = types;
    }

    record PaymentTypeDto(String paymentType, String serviceLevel, boolean available,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY) List<String> proxyMethods) {
        static PaymentTypeDto of(PaymentTypeStatus s) {
            return new PaymentTypeDto(s.paymentType(), s.serviceLevel(), s.available(), s.proxyMethods());
        }
    }

    record PaymentTypeListDto(List<PaymentTypeDto> data) {
    }

    @GetMapping
    @PreAuthorize(CustomerAccess.READ)
    ResponseEntity<PaymentTypeListDto> list() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new PaymentTypeListDto(types.list(Caller.current().tenantId()).stream().map(PaymentTypeDto::of).toList()));
    }
}
