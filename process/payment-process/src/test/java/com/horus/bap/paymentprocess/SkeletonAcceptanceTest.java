package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.horus.bap.paymentprocess.application.port.out.CaseStore;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import io.github.dhluong90.bpm.process.api.ProcessEngine;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * End-to-end Slice 0 acceptance test (W93a): exercises the real {@code payment-process} API, Process Engine, Rule
 * Engine, and REST gateways against stateful, idempotent downstream doubles for {@code payments} (Payment Order v2, with
 * a hub that settles at submission), {@code customer} and the alerts endpoint.
 */
@SpringBootTest(properties = {"horus.bpm.processes.jobs.poll-interval=50ms"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class SkeletonAcceptanceTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    private static final String A1 = "100-200001-1";
    private static final String A2 = "100-200002-9";

    static final HttpServer DOWNSTREAM_SERVER;
    static final ObjectMapper JSON = new ObjectMapper();

    static final Map<String, Long> BOOKED_BALANCE = new ConcurrentHashMap<>();
    static final Map<String, Long> AVAILABLE_BALANCE = new ConcurrentHashMap<>();
    static final Map<String, String> PAYMENT_ORDERS = new ConcurrentHashMap<>();
    static final Map<String, Long> ORDER_AMOUNTS = new ConcurrentHashMap<>();
    static final Map<String, String> ORDER_DEBTORS = new ConcurrentHashMap<>();
    static final Map<String, String> ORDER_CREDITORS = new ConcurrentHashMap<>();
    static final List<String> RELEASED = new CopyOnWriteArrayList<>();
    static final String ORDERS = "/api/v2/payment-orders";
    static final Map<String, String> IDEM_RESPONSES = new ConcurrentHashMap<>();
    static final AtomicInteger RESERVATION_SEQ = new AtomicInteger();
    static final AtomicInteger SUBMISSIONS = new AtomicInteger();
    static final AtomicInteger ALERT_SEQ = new AtomicInteger();
    static final List<String> DISPATCHED_ALERTS = new CopyOnWriteArrayList<>();

    static {
        POSTGRES.start();
        try {
            DOWNSTREAM_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            DOWNSTREAM_SERVER.createContext("/api/v1/", SkeletonAcceptanceTest::handleDownstream);
            DOWNSTREAM_SERVER.createContext("/api/v2/", SkeletonAcceptanceTest::handleDownstream);
            DOWNSTREAM_SERVER.createContext("/screening/v1/", SkeletonAcceptanceTest::handleDownstream);
            DOWNSTREAM_SERVER.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @AfterAll
    static void stopServer() {
        DOWNSTREAM_SERVER.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String base = "http://localhost:" + DOWNSTREAM_SERVER.getAddress().getPort();
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payment_process");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("payment-process.downstream.payments-url", () -> base);
        r.add("payment-process.downstream.customer-url", () -> base);
        r.add("payment-process.downstream.screening-url", () -> base);
    }

    @TestConfiguration
    static class TestSecurity {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                throw new IllegalStateException("tests use jwt() post processor");
            };
        }
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;
    @Autowired CaseStore cases;
    @Autowired ProcessEngine engine;

    private PaymentProcessDrain processes;

    /** No payment of this test may still be running, and calling the downstream doubles, after it ends. */
    @AfterEach
    void drain() {
        processes.drain();
    }

    @BeforeEach
    void resetState() {
        processes = new PaymentProcessDrain(cases, engine, mapper);
        BOOKED_BALANCE.clear();
        AVAILABLE_BALANCE.clear();
        BOOKED_BALANCE.put(A1, 500_000L);
        AVAILABLE_BALANCE.put(A1, 500_000L);
        BOOKED_BALANCE.put(A2, 100_000L);
        AVAILABLE_BALANCE.put(A2, 100_000L);
        PAYMENT_ORDERS.clear();
        ORDER_AMOUNTS.clear();
        ORDER_DEBTORS.clear();
        ORDER_CREDITORS.clear();
        RELEASED.clear();
        IDEM_RESPONSES.clear();
        RESERVATION_SEQ.set(0);
        SUBMISSIONS.set(0);
        ALERT_SEQ.set(0);
        DISPATCHED_ALERTS.clear();
    }

    private static RequestPostProcessor satish() {
        return ExchangedTokens.jwt("bank-a", "C-1001").authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"),
                new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    @Test
    void onUsTransferCompletesReplayChangesNothingAndRefusalEndsRejected() throws Exception {
        // 1. Happy path: S$200.00 Everyday (A1) -> Savings (A2)
        String transferBody = transferPayload(A1, A2, 20_000L);
        MvcResult firstAccepted = processes.track(mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-ok-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody))
                .andReturn());
        assertThat(firstAccepted.getResponse().getStatus()).isEqualTo(202);
        String okPaymentId = mapper.readTree(firstAccepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode completed = awaitFinished(okPaymentId);
        assertThat(completed.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(480_000L);
        assertThat(AVAILABLE_BALANCE.get(A1)).isEqualTo(480_000L);
        assertThat(BOOKED_BALANCE.get(A2)).isEqualTo(120_000L);
        assertThat(SUBMISSIONS.get()).isEqualTo(1);
        assertThat(PAYMENT_ORDERS.get(okPaymentId)).isEqualTo("SETTLED");
        assertThat(DISPATCHED_ALERTS).hasSize(1);
        assertThat(DISPATCHED_ALERTS.get(0)).contains("PAYMENT_COMPLETED");

        // 2. Replay with identical key & body: returns same paymentId, zero state change
        MvcResult replayed = processes.track(mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-ok-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody))
                .andReturn());
        assertThat(replayed.getResponse().getStatus()).isEqualTo(200);
        assertThat(replayed.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(replayed.getResponse().getContentAsString()).isEqualTo(firstAccepted.getResponse().getContentAsString());
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(480_000L);
        assertThat(BOOKED_BALANCE.get(A2)).isEqualTo(120_000L);
        assertThat(SUBMISSIONS.get()).isEqualTo(1);
        assertThat(ALERT_SEQ.get()).isEqualTo(1);

        // 3. Over-limit refusal (S$3,500.00): ends REJECTED with LIMIT_EXCEEDED, no reservation, balances unchanged
        MvcResult overLimitAccepted = processes.track(mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-limit-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferPayload(A1, A2, 350_000L)))
                .andReturn());
        assertThat(overLimitAccepted.getResponse().getStatus()).isEqualTo(202);
        String overLimitId = mapper.readTree(overLimitAccepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode limitRejected = awaitFinished(overLimitId);
        assertThat(limitRejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(limitRejected.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(PAYMENT_ORDERS.get(overLimitId)).isEqualTo("FAILED");
        assertThat(RESERVATION_SEQ.get()).isEqualTo(1);
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(480_000L);

        // 4. Insufficient-funds refusal: S$1,000.00 against a balance of S$500.00, within the daily limit. The limit is released.
        AVAILABLE_BALANCE.put(A1, 50_000L);
        BOOKED_BALANCE.put(A1, 50_000L);
        MvcResult insuffAccepted = processes.track(mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-insuff-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferPayload(A1, A2, 100_000L)))
                .andReturn());
        assertThat(insuffAccepted.getResponse().getStatus()).isEqualTo(202);
        String insuffId = mapper.readTree(insuffAccepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode insuffRejected = awaitFinished(insuffId);
        assertThat(insuffRejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(insuffRejected.get("reasonCode").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(PAYMENT_ORDERS.get(insuffId)).isEqualTo("FAILED");
        assertThat(RELEASED).containsExactly("pay:" + insuffId);
        assertThat(SUBMISSIONS.get()).isEqualTo(1);
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(50_000L);
        assertThat(BOOKED_BALANCE.get(A2)).isEqualTo(120_000L);
        assertThat(DISPATCHED_ALERTS).hasSize(3);
        assertThat(DISPATCHED_ALERTS.get(2)).contains("PAYMENT_NOT_COMPLETED");
    }

    /** Waits for the whole payment-order process to end (see {@link PaymentProcessDrain}), then reads the case. */
    private JsonNode awaitFinished(String paymentId) throws Exception {
        processes.awaitEnded(paymentId);
        return mapper.readTree(mvc.perform(get("/process/v1/payments/" + paymentId).with(satish()))
                .andReturn().getResponse().getContentAsString());
    }

    private static String transferPayload(String from, String to, long amountMinor) {
        return "{\"paymentType\":\"INTERNAL_TRANSFER\",\"debtorAccountId\":\"" + from + "\",\"creditorAccountId\":\""
                + to + "\",\"instructedAmount\":{\"currency\":\"SGD\",\"amountMinor\":" + amountMinor
                + "},\"remittanceInformation\":{\"unstructured\":\"Skeleton acceptance\"}}";
    }

    private static synchronized void handleDownstream(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getPath();
        String key = exchange.getRequestHeaders().getFirst("Idempotency-Key");
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

        if ("POST".equals(method) && path.equals("/screening/v1/screen")) {
            sendJson(exchange, 200, "{\"status\":\"CLEAR\",\"screeningRef\":\"scr-1\",\"score\":0}");
            return;
        }
        if ("GET".equals(method) && path.startsWith("/api/v1/accounts/") && path.endsWith("/facts")) {
            String accountId = path.substring("/api/v1/accounts/".length(), path.length() - "/facts".length());
            String product = A2.equals(accountId) ? "SAVINGS" : "EVERYDAY";
            sendJson(exchange, 200, "{\"accountId\":\"" + accountId
                    + "\",\"partyId\":\"C-1001\",\"currency\":\"SGD\",\"status\":\"ACTIVE\",\"productCode\":\""
                    + product + "\",\"restrictions\":[]}");
            return;
        }
        if ("GET".equals(method) && path.endsWith("/payment-facts")) {
            sendJson(exchange, 200,
                    "{\"partyId\":\"C-1001\",\"fullName\":\"Satish Kumar\",\"status\":\"ACTIVE\","
                            + "\"kycState\":\"CURRENT\",\"segment\":\"PRESTIGE\",\"restricted\":false,\"channel\":\"PWA\"}");
            return;
        }
        if ("GET".equals(method) && path.contains("/account-relationships/")) {
            String accountId = path.substring(path.lastIndexOf('/') + 1);
            sendJson(exchange, 200, "{\"partyId\":\"C-1001\",\"accountId\":\"" + accountId
                    + "\",\"linked\":true,\"relationshipType\":\"OWNER\",\"mandateType\":\"SINGLE\",\"canDebit\":true}");
            return;
        }

        if (key != null && IDEM_RESPONSES.containsKey(path + "|" + key)) {
            sendJson(exchange, 200, IDEM_RESPONSES.get(path + "|" + key));
            return;
        }

        if ("GET".equals(method) && path.startsWith(ORDERS + "/") && path.endsWith("/duplicate")) {
            sendJson(exchange, 200, "{\"duplicate\":false}");
            return;
        }
        if ("GET".equals(method) && path.startsWith(ORDERS + "/")) {
            sendJson(exchange, 200, orderJson(path.substring(ORDERS.length() + 1)));
            return;
        }
        if ("POST".equals(method) && ORDERS.equals(path)) {
            JsonNode req = JSON.readTree(body);
            String paymentId = req.get("paymentId").asString();
            ORDER_AMOUNTS.put(paymentId, req.get("amount").get("amountMinor").asLong());
            ORDER_DEBTORS.put(paymentId, req.get("debtorAccount").get("accountId").asString());
            ORDER_CREDITORS.put(paymentId, req.get("creditor").get("accountNumber").asString());
            PAYMENT_ORDERS.put(paymentId, "INITIATED");
            reply(exchange, path, key, 201, orderJson(paymentId));
            return;
        }
        if ("POST".equals(method) && "/api/v1/limit-reservations".equals(path)) {
            String reply = "{\"reservationId\":\"lrs_" + RESERVATION_SEQ.incrementAndGet() + "\",\"status\":\"RESERVED\"}";
            reply(exchange, path, key, 201, reply);
            return;
        }
        if ("POST".equals(method) && "/api/v1/limit-reservations:release-by-key".equals(path)) {
            RELEASED.add(JSON.readTree(body).get("reservationKey").asString());
            reply(exchange, path, key, 200, "{\"status\":\"RELEASED\"}");
            return;
        }
        if ("POST".equals(method) && path.startsWith(ORDERS + "/") && path.contains(":")) {
            String paymentId = path.substring(ORDERS.length() + 1, path.indexOf(':'));
            String action = path.substring(path.indexOf(':') + 1);
            switch (action) {
                case "validate" -> PAYMENT_ORDERS.put(paymentId, "VALIDATED");
                case "authorise" -> {
                    // Pattern B: the channel hold at authorise is refused when the balance does not cover the amount.
                    long minor = ORDER_AMOUNTS.get(paymentId);
                    if (minor > AVAILABLE_BALANCE.getOrDefault(ORDER_DEBTORS.get(paymentId), 0L)) {
                        sendJson(exchange, 422, "{\"code\":\"INSUFFICIENT_FUNDS\",\"detail\":\"Insufficient funds\"}");
                        return;
                    }
                    PAYMENT_ORDERS.put(paymentId, "AUTHORISED");
                }
                case "submit-to-hub" -> {
                    // The simulated hub settles an own transfer at once: the core moves the money, payments records SETTLED.
                    SUBMISSIONS.incrementAndGet();
                    long minor = ORDER_AMOUNTS.get(paymentId);
                    String from = ORDER_DEBTORS.get(paymentId);
                    String to = ORDER_CREDITORS.get(paymentId);
                    BOOKED_BALANCE.merge(from, -minor, Long::sum);
                    AVAILABLE_BALANCE.merge(from, -minor, Long::sum);
                    BOOKED_BALANCE.merge(to, minor, Long::sum);
                    AVAILABLE_BALANCE.merge(to, minor, Long::sum);
                    PAYMENT_ORDERS.put(paymentId, "SETTLED");
                }
                case "reject" -> PAYMENT_ORDERS.put(paymentId, "FAILED");
                default -> {
                    sendJson(exchange, 404, "{\"code\":\"NOT_FOUND\"}");
                    return;
                }
            }
            reply(exchange, path, key, 200, orderJson(paymentId));
            return;
        }
        if ("POST".equals(method) && "/api/v1/alerts".equals(path)) {
            DISPATCHED_ALERTS.add(body);
            int seq = ALERT_SEQ.incrementAndGet();
            String reply = "{\"alertId\":\"alt_" + seq + "\",\"status\":\"SENT\"}";
            IDEM_RESPONSES.put(path + "|" + key, reply);
            sendJson(exchange, 201, reply);
            return;
        }
        sendJson(exchange, 404, "{\"code\":\"NOT_FOUND\",\"message\":\"" + path + "\"}");
    }

    private static String orderJson(String paymentId) {
        String status = PAYMENT_ORDERS.getOrDefault(paymentId, "INITIATED");
        String submission = "SETTLED".equals(status) ? ",\"submission\":{\"state\":\"SETTLED\",\"submittedAt\":\"2026-12-09T08:00:00Z\"}" : "";
        return "{\"paymentId\":\"" + paymentId + "\",\"status\":\"" + status + "\",\"hubPending\":false" + submission
                + ",\"projectedDailyTotal\":{\"currency\":\"SGD\",\"amountMinor\":" + ORDER_AMOUNTS.getOrDefault(paymentId, 0L) + "}}";
    }

    private static void reply(HttpExchange exchange, String path, String key, int status, String json) throws IOException {
        if (key != null) {
            IDEM_RESPONSES.put(path + "|" + key, json);
        }
        sendJson(exchange, status, json);
    }

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
