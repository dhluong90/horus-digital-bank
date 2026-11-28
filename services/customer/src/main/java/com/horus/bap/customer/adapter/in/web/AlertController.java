package com.horus.bap.customer.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.commons.web.IdempotentExecutor;
import com.horus.bap.commons.web.ProblemException;
import com.horus.bap.customer.adapter.in.web.Dtos.AlertDto;
import com.horus.bap.customer.adapter.in.web.Dtos.AlertRequest;
import com.horus.bap.customer.application.port.in.AlertUseCase;
import com.horus.bap.customer.application.port.in.AlertUseCase.SendAlert;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Real-time alert and payment receipt endpoint (W51). */
@RestController
@RequestMapping("/api/v1")
class AlertController {

    private static final Set<String> CHANNELS = Set.of("PUSH", "EMAIL", "SMS", "PUSH_AND_EMAIL");

    private final AlertUseCase alerts;
    private final IdempotentExecutor idempotent;

    AlertController(AlertUseCase alerts, IdempotentExecutor idempotent) {
        this.alerts = alerts;
        this.idempotent = idempotent;
    }

    @PostMapping("/alerts")
    @PreAuthorize("hasAuthority('SCOPE_svc:customer.write')")
    ResponseEntity<AlertDto> send(@RequestHeader("Idempotency-Key") String key, @RequestBody AlertRequest body) {
        if (body == null || body.partyId() == null || body.partyId().isBlank()
                || body.channel() == null || body.message() == null || body.message().isBlank()) {
            throw ProblemException.validation("body", "partyId, channel and message are required");
        }
        if (!CHANNELS.contains(body.channel())) {
            throw ProblemException.validation("channel", "must be PUSH, EMAIL, SMS or PUSH_AND_EMAIL");
        }
        Caller caller = Caller.current();
        String fingerprint = "alert|" + body.partyId() + "|" + body.channel() + "|" + body.event() + "|"
                + body.template() + "|" + body.message() + "|"
                + (body.amount() == null ? "" : body.amount().currency() + ":" + body.amount().amountMinor())
                + "|" + body.reference();
        var res = idempotent.execute(caller.tenantId(), "sendAlert", key, fingerprint, 201, AlertDto.class,
                () -> AlertDto.of(alerts.send(new SendAlert(caller.tenantId(), key, body.partyId(), body.channel(),
                        body.event(), body.template(), body.message(),
                        body.amount() == null ? null : body.amount().toMoney(),
                        body.payeeNameMasked(), body.reference(), Correlation.current()))));
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(res.status());
        if (res.replay()) {
            builder.header("Idempotency-Replayed", "true");
        }
        return builder.body(res.body());
    }
}
