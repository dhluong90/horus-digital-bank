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

/**
 * Server-sent events of the signed-in customer: {@code payment.status} when a payment waits for the customer or ends, and
 * {@code payment.tracking} when the tracking of an overseas payment has something new to read (#659).
 */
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
        AutoCloseable subscription = updates.subscribe(caller.tenantId(), caller.requireCustomer(), status -> send(emitter, "payment.status", Dtos.Status.of(status)),
                paymentId -> send(emitter, "payment.tracking", new TrackingChanged(paymentId)));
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

    /** Only which payment: the app reads the steps with {@code GET /v1/payments/{paymentId}/tracking}. */
    record TrackingChanged(String paymentId) {
    }

    private static void send(SseEmitter emitter, String event, Object data) {
        try {
            emitter.send(SseEmitter.event().name(event).data(data, MediaType.APPLICATION_JSON));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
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
