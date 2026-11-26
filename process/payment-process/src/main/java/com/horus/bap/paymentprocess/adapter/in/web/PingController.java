package com.horus.bap.paymentprocess.adapter.in.web;

import com.horus.bap.paymentprocess.application.port.in.PingUseCase;
import com.horus.bap.paymentprocess.domain.model.PingReply;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PingController {

    private final PingUseCase ping;

    PingController(PingUseCase ping) {
        this.ping = ping;
    }

    @GetMapping("/process/v1/ping")
    PingReply ping() {
        return ping.ping();
    }
}
