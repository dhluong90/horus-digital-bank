package com.horus.bap.paymentsbff.adapter.out.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** What the BFF sends to payments for a Money Lock, and how payments' answers map. */
class RestMoneyLocksGatewayTest {

    static final String ID = "lck_Qm9uZXNfYW5kX3N0b25lc19hbmRfd2F0ZXI";
    static final String LOCK = "{\"lockId\":\"" + ID + "\",\"accountId\":\"100-200001-1\",\"amount\":{\"currency\":\"SGD\",\"amountMinor\":500000},"
            + "\"status\":\"LOCKED\",\"lockedAt\":\"2026-12-12T09:00:00Z\",\"balance\":{\"currency\":\"SGD\",\"amountMinor\":1250000},"
            + "\"availableBalance\":{\"currency\":\"SGD\",\"amountMinor\":750000},\"extra\":1}";

    private HttpServer server;
    private final AtomicReference<String> seen = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private RestMoneyLocksGateway answering(int status, String body, String... headers) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            seen.set(ex.getRequestMethod() + " " + ex.getRequestURI().getRawPath() + " customer=" + ex.getRequestHeaders().getFirst("X-Customer-Id")
                    + " key=" + ex.getRequestHeaders().getFirst("Idempotency-Key") + " body=" + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            for (int i = 0; i + 1 < headers.length; i += 2) {
                ex.getResponseHeaders().set(headers[i], headers[i + 1]);
            }
            ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                ex.getResponseBody().write(bytes);
            }
            ex.close();
        });
        server.start();
        return new RestMoneyLocksGateway(RestClient.builder().baseUrl("http://localhost:" + server.getAddress().getPort()).build(),
                JsonMapper.builder().build(), new ServiceTokenProvider(null, "c", null, RestClient.builder(), Clock.systemUTC()));
    }

    @Test
    void readAvailabilityAndPolicyCallTheirRoutes() throws IOException {
        RestMoneyLocksGateway g = answering(200, LOCK.replace("LOCKED", "RELEASED"));
        assertThat(g.read("bank-a", "C-1001", ID).status()).isEqualTo("RELEASED");
        assertThat(seen.get()).startsWith("GET /api/v1/money-locks/" + ID + " customer=C-1001");
        stop();
        g = answering(200, "{\"accountId\":\"100-200001-1\",\"balance\":{\"currency\":\"SGD\",\"amountMinor\":1250000},"
                + "\"availableBalance\":{\"currency\":\"SGD\",\"amountMinor\":750000}}");
        assertThat(g.availability("bank-a", "C-1001", "100-200001-1").availableBalance()).isEqualTo(Money.ofMinor("SGD", 750000));
        assertThat(seen.get()).startsWith("GET /api/v1/money-locks/availability customer=C-1001");
        stop();
        g = answering(200, "{\"unlockWaitHours\":48}");
        assertThat(g.unlockWaitHours("bank-a", "C-1001")).isEqualTo(48);
        assertThat(seen.get()).startsWith("GET /api/v1/money-locks/policy customer=C-1001");
    }

    @Test
    void lockSendsTheCustomerInTheHeaderAndReadsPaymentsFigures() throws IOException {
        var out = answering(201, LOCK).lock("bank-a", "C-1001", "k-1", "100-200001-1", Money.ofMinor("SGD", 500000));
        assertThat(out.replayed()).isFalse();
        assertThat(out.lock().availableBalance()).isEqualTo(Money.ofMinor("SGD", 750000));
        assertThat(seen.get()).startsWith("POST /api/v1/money-locks customer=C-1001 key=k-1").contains("\"amountMinor\":500000");
    }

    @Test
    void aLock200IsAReplay() throws IOException {
        assertThat(answering(200, LOCK).lock("bank-a", "C-1001", "k-1", "100-200001-1", Money.ofMinor("SGD", 500000)).replayed()).isTrue();
    }

    @Test
    void unlockPostsTheTokenToTheActionPathAndOnly200WithTheHeaderIsAReplay() throws IOException {
        var out = answering(200, LOCK).requestUnlock("bank-a", "C-1001", "u-1", ID, "sut_x");
        assertThat(out.replayed()).isFalse();
        assertThat(seen.get()).startsWith("POST /api/v1/money-locks/" + ID + ":request-unlock customer=C-1001 key=u-1").contains("\"stepUpToken\":\"sut_x\"");
        stop();
        assertThat(answering(200, LOCK, "Idempotency-Replayed", "true").requestUnlock("bank-a", "C-1001", "u-1", ID, "sut_x").replayed()).isTrue();
    }

    @Test
    void cancelSendsNoToken() throws IOException {
        answering(200, LOCK).cancelUnlock("bank-a", "C-1001", "c-1", ID);
        assertThat(seen.get()).startsWith("POST /api/v1/money-locks/" + ID + ":cancel-unlock customer=C-1001 key=c-1").doesNotContain("stepUpToken");
    }

    @Test
    void listReadsTheCustomersLocks() throws IOException {
        var locks = answering(200, "{\"locks\":[" + LOCK + "]}").list("bank-a", "C-1001");
        assertThat(locks).hasSize(1);
        assertThat(locks.get(0).status()).isEqualTo("LOCKED");
        assertThat(seen.get()).startsWith("GET /api/v1/money-locks customer=C-1001");
    }

    @Test
    void aListedCodeIsMappedAndAnUnlistedOneIsUnavailable() throws IOException {
        var problem = "{\"code\":\"MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE\",\"detail\":\"available 7500.00, rule R9\"}";
        assertThatThrownBy(() -> answering(422, problem).lock("bank-a", "C-1001", "k", "a", Money.ofMinor("SGD", 1)))
                .isInstanceOfSatisfying(PaymentProcess.Refused.class, e -> {
                    assertThat(e.code()).isEqualTo("MONEY_LOCK_AMOUNT_EXCEEDS_AVAILABLE");
                    assertThat(e.getMessage()).doesNotContain("7500").doesNotContain("R9");
                });
        stop();
        assertThatThrownBy(() -> answering(422, "{\"code\":\"SCAM_SCORE_HIGH\"}").lock("bank-a", "C-1001", "k", "a", Money.ofMinor("SGD", 1)))
                .isInstanceOf(PaymentProcess.Unavailable.class);
    }
}
