package @PKG@.adapter.in.web;

import @PKG@.application.port.in.PingUseCase;
import @PKG@.domain.model.PingReply;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
class PingController {

    private final PingUseCase ping;

    PingController(PingUseCase ping) {
        this.ping = ping;
    }

    @GetMapping("@PINGPATH@")
    PingReply ping() {
        return ping.ping();
    }
}
