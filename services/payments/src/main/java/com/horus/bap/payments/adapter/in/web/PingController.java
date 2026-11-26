package com.horus.bap.payments.adapter.in.web;

import com.horus.bap.payments.application.port.in.PingUseCase;
import com.horus.bap.payments.domain.model.PingReply;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PingController {

    private final PingUseCase ping;

    PingController(PingUseCase ping) {
        this.ping = ping;
    }

    @GetMapping("/api/v1/ping")
    PingReply ping() {
        return ping.ping();
    }
}
