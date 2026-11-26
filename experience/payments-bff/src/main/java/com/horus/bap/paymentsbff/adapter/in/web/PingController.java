package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.paymentsbff.application.port.in.PingUseCase;
import com.horus.bap.paymentsbff.domain.model.PingReply;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PingController {

    private final PingUseCase ping;

    PingController(PingUseCase ping) {
        this.ping = ping;
    }

    @GetMapping("/v1/payments/ping")
    PingReply ping() {
        return ping.ping();
    }
}
