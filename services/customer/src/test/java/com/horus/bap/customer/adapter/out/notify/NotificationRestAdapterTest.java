package com.horus.bap.customer.adapter.out.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.customer.application.port.out.NotificationPort.NotificationCommand;
import com.horus.bap.customer.application.port.out.NotificationPort.NotifyUnavailableException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class NotificationRestAdapterTest {

    @Test
    void sendsNotificationWithIdempotencyKeyAndHandles503() throws IOException {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> seenKey = new AtomicReference<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/notify/v1/messages", exchange -> {
            calls.incrementAndGet();
            seenKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            if (calls.get() > 1) {
                byte[] err = "{\"code\":\"NOTIFY_UNAVAILABLE\",\"title\":\"down\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
                exchange.sendResponseHeaders(503, err.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(err);
                }
                return;
            }
            byte[] ok = """
                    {"notificationId":"NTF-000001","partyId":"C-1001","channel":"PUSH","message":"Transfer sent","status":"SENT","sentAt":"2026-12-01T09:00:00Z"}"""
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(201, ok.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(ok);
            }
        });
        server.start();
        try {
            NotificationRestAdapter adapter = new NotificationRestAdapter(
                    RestClient.builder().baseUrl("http://localhost:" + server.getAddress().getPort()).build());
            var receipt = adapter.send("alert-key-1", new NotificationCommand(
                    "C-1001", "PUSH", "COMPLETED", "PAYMENT_COMPLETED",
                    "Transfer sent", Money.of("SGD", "200.00"), "ROHAN **", "pmt_1"));
            assertThat(receipt.notificationId()).isEqualTo("NTF-000001");
            assertThat(receipt.status()).isEqualTo("SENT");
            assertThat(seenKey.get()).isEqualTo("alert-key-1");

            assertThatThrownBy(() -> adapter.send("alert-key-2", new NotificationCommand(
                    "C-1001", "PUSH", null, null, "Retry", null, null, null)))
                    .isInstanceOf(NotifyUnavailableException.class);
        } finally {
            server.stop(0);
        }
    }
}
