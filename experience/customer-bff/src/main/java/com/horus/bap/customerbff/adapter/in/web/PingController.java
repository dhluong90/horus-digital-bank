package com.horus.bap.customerbff.adapter.in.web;

import com.horus.bap.customerbff.application.port.in.PingUseCase;
import com.horus.bap.customerbff.domain.model.PingReply;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PingController {

    private final PingUseCase ping;

    PingController(PingUseCase ping) {
        this.ping = ping;
    }

    @GetMapping("/v1/ping")
    PingReply ping() {
        return ping.ping();
    }
}
