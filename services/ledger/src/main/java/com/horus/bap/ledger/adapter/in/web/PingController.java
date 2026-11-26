package com.horus.bap.ledger.adapter.in.web;

import com.horus.bap.ledger.application.port.in.PingUseCase;
import com.horus.bap.ledger.domain.model.PingReply;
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
