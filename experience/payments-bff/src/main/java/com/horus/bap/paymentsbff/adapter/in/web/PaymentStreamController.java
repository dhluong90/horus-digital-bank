package com.horus.bap.paymentsbff.adapter.in.web;

import com.horus.bap.commons.web.Caller;
import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Server-sent events: one payment.status event for each payment of the signed-in customer that finishes. */
@RestController
@RequestMapping("/v1/payments")
class PaymentStreamController {

    private final PaymentUpdates updates;
    private final List<SseEmitter> open = new CopyOnWriteArrayList<>();

    PaymentStreamController(PaymentUpdates updates) {
        this.updates = updates;
    }

    @GetMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAuthority('SCOPE_payments:read')")
    SseEmitter stream() throws Exception {
        Caller caller = Caller.current();
        SseEmitter emitter = new SseEmitter(0L);
        AutoCloseable subscription = updates.subscribe(caller.tenantId(), caller.requireCustomer(), status -> {
            try {
                emitter.send(SseEmitter.event().name("payment.status").data(Dtos.Status.of(status), MediaType.APPLICATION_JSON));
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        });
        Runnable close = () -> {
            open.remove(emitter);
            try {
                subscription.close();
            } catch (Exception ignored) {
                // nothing to release
            }
        };
        emitter.onCompletion(close);
        emitter.onTimeout(close);
        emitter.onError(e -> close.run());
        open.add(emitter);
        emitter.send(SseEmitter.event().comment("connected"));
        return emitter;
    }

    @Scheduled(fixedRate = 20_000)
    void keepAlive() {
        for (SseEmitter e : open) {
            try {
                e.send(SseEmitter.event().comment("keep-alive"));
            } catch (IOException | RuntimeException ex) {
                open.remove(e);
            }
        }
    }
}
