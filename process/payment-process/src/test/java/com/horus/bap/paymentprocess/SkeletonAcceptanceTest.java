package com.horus.bap.paymentprocess;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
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
 * Engine, and REST gateways against stateful, idempotent downstream doubles for {@code payments}, {@code ledger}, and
 * {@code customer}.
 */
@SpringBootTest(properties = {"horus.bpm.processes.jobs.poll-interval=50ms"})
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class SkeletonAcceptanceTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");

    private static final String A1 = "acc_01JD00000000000000000000A1";
    private static final String A2 = "acc_01JD00000000000000000000A2";

    static final HttpServer DOWNSTREAM_SERVER;
    static final ObjectMapper JSON = new ObjectMapper();

    static final Map<String, Long> BOOKED_BALANCE = new ConcurrentHashMap<>();
    static final Map<String, Long> AVAILABLE_BALANCE = new ConcurrentHashMap<>();
    static final Map<String, String> PAYMENT_ORDERS = new ConcurrentHashMap<>();
    static final Map<String, Long> ORDER_AMOUNTS = new ConcurrentHashMap<>();
    static final Map<String, String> HOLD_ACCOUNTS = new ConcurrentHashMap<>();
    static final Map<String, Long> HOLD_AMOUNTS = new ConcurrentHashMap<>();
    static final Map<String, String> IDEM_RESPONSES = new ConcurrentHashMap<>();
    static final AtomicLong DAILY_TOTAL = new AtomicLong();
    static final AtomicInteger HOLD_SEQ = new AtomicInteger();
    static final AtomicInteger JOURNAL_SEQ = new AtomicInteger();
    static final AtomicInteger ALERT_SEQ = new AtomicInteger();
    static final List<String> DISPATCHED_ALERTS = new CopyOnWriteArrayList<>();
    static final List<String> POSTED_SCHEMES = new CopyOnWriteArrayList<>();

    static {
        POSTGRES.start();
        try {
            DOWNSTREAM_SERVER = HttpServer.create(new InetSocketAddress(0), 0);
            DOWNSTREAM_SERVER.createContext("/api/v1/", SkeletonAcceptanceTest::handleDownstream);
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
        r.add("payment-process.downstream.ledger-url", () -> base);
        r.add("payment-process.downstream.customer-url", () -> base);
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

    @BeforeEach
    void resetState() {
        BOOKED_BALANCE.clear();
        AVAILABLE_BALANCE.clear();
        BOOKED_BALANCE.put(A1, 500_000L);
        AVAILABLE_BALANCE.put(A1, 500_000L);
        BOOKED_BALANCE.put(A2, 100_000L);
        AVAILABLE_BALANCE.put(A2, 100_000L);
        PAYMENT_ORDERS.clear();
        ORDER_AMOUNTS.clear();
        HOLD_ACCOUNTS.clear();
        HOLD_AMOUNTS.clear();
        IDEM_RESPONSES.clear();
        DAILY_TOTAL.set(0);
        HOLD_SEQ.set(0);
        JOURNAL_SEQ.set(0);
        ALERT_SEQ.set(0);
        DISPATCHED_ALERTS.clear();
        POSTED_SCHEMES.clear();
    }

    private static RequestPostProcessor satish() {
        return jwt().jwt(j -> j.claim("tenant_id", "bank-a").claim("customer_id", "C-1001")).authorities(
                new SimpleGrantedAuthority("SCOPE_svc:payment.start"),
                new SimpleGrantedAuthority("SCOPE_svc:payment.read"),
                new SimpleGrantedAuthority("ROLE_PAYMENT_CHANNEL"));
    }

    @Test
    void onUsTransferCompletesReplayChangesNothingAndRefusalEndsRejected() throws Exception {
        // 1. Happy path: S$200.00 Everyday (A1) -> Savings (A2)
        String transferBody = transferPayload(A1, A2, 20_000L);
        MvcResult firstAccepted = mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-ok-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody))
                .andReturn();
        assertThat(firstAccepted.getResponse().getStatus()).isEqualTo(202);
        String okPaymentId = mapper.readTree(firstAccepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode completed = awaitFinished(okPaymentId);
        assertThat(completed.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(480_000L);
        assertThat(AVAILABLE_BALANCE.get(A1)).isEqualTo(480_000L);
        assertThat(BOOKED_BALANCE.get(A2)).isEqualTo(120_000L);
        assertThat(POSTED_SCHEMES).containsExactly("ONUS_TRANSFER");
        assertThat(PAYMENT_ORDERS.get(okPaymentId)).isEqualTo("COMPLETED");
        assertThat(DISPATCHED_ALERTS).hasSize(1);
        assertThat(DISPATCHED_ALERTS.get(0)).contains("PAYMENT_COMPLETED");

        // 2. Replay with identical key & body: returns same paymentId, zero state change
        MvcResult replayed = mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-ok-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferBody))
                .andReturn();
        assertThat(replayed.getResponse().getStatus()).isEqualTo(200);
        assertThat(replayed.getResponse().getHeader("Idempotency-Replayed")).isEqualTo("true");
        assertThat(replayed.getResponse().getContentAsString()).isEqualTo(firstAccepted.getResponse().getContentAsString());
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(480_000L);
        assertThat(BOOKED_BALANCE.get(A2)).isEqualTo(120_000L);
        assertThat(JOURNAL_SEQ.get()).isEqualTo(1);
        assertThat(ALERT_SEQ.get()).isEqualTo(1);

        // 3. Over-limit refusal (S$3,500.00): ends REJECTED with LIMIT_EXCEEDED, no hold placed, balances unchanged
        MvcResult overLimitAccepted = mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-limit-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferPayload(A1, A2, 350_000L)))
                .andReturn();
        assertThat(overLimitAccepted.getResponse().getStatus()).isEqualTo(202);
        String overLimitId = mapper.readTree(overLimitAccepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode limitRejected = awaitFinished(overLimitId);
        assertThat(limitRejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(limitRejected.get("reasonCode").asString()).isEqualTo("LIMIT_EXCEEDED");
        assertThat(PAYMENT_ORDERS.get(overLimitId)).isEqualTo("REJECTED");
        assertThat(HOLD_SEQ.get()).isEqualTo(1);
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(480_000L);

        // 4. Insufficient-funds refusal (S$5,000 from balance S$4,800): wait, keep within daily limit S$3,000 by setting balance down
        AVAILABLE_BALANCE.put(A1, 50_000L);
        BOOKED_BALANCE.put(A1, 50_000L);
        MvcResult insuffAccepted = mvc.perform(post("/process/v1/payments").with(satish())
                        .header("Idempotency-Key", "w93a-insuff-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(transferPayload(A1, A2, 100_000L)))
                .andReturn();
        assertThat(insuffAccepted.getResponse().getStatus()).isEqualTo(202);
        String insuffId = mapper.readTree(insuffAccepted.getResponse().getContentAsString()).get("paymentId").asString();

        JsonNode insuffRejected = awaitFinished(insuffId);
        assertThat(insuffRejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(insuffRejected.get("reasonCode").asString()).isEqualTo("INSUFFICIENT_FUNDS");
        assertThat(PAYMENT_ORDERS.get(insuffId)).isEqualTo("REJECTED");
        assertThat(BOOKED_BALANCE.get(A1)).isEqualTo(50_000L);
        assertThat(BOOKED_BALANCE.get(A2)).isEqualTo(120_000L);
        assertThat(DISPATCHED_ALERTS).hasSize(3);
        assertThat(DISPATCHED_ALERTS.get(2)).contains("PAYMENT_NOT_COMPLETED");
    }

    private JsonNode awaitFinished(String paymentId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            String body = mvc.perform(get("/process/v1/payments/" + paymentId).with(satish()))
                    .andReturn().getResponse().getContentAsString();
            JsonNode node = mapper.readTree(body);
            if (!"PENDING".equals(node.path("status").asString())) {
                return node;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("payment " + paymentId + " remained PENDING");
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

        if ("GET".equals(method) && "/api/v1/accounts".equals(path)) {
            sendJson(exchange, 200, "{\"data\":[{\"accountId\":\"" + A1 + "\",\"currency\":\"SGD\"},{\"accountId\":\""
                    + A2 + "\",\"currency\":\"SGD\"}]}");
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

        if ("POST".equals(method) && "/api/v1/payment-orders".equals(path)) {
            JsonNode req = JSON.readTree(body);
            String paymentId = req.get("paymentId").asString();
            long minor = req.get("instructedAmount").get("amountMinor").asLong();
            ORDER_AMOUNTS.put(paymentId, minor);
            PAYMENT_ORDERS.put(paymentId, "CREATED");
            long projected = DAILY_TOTAL.get() + minor;
            String reply = "{\"paymentId\":\"" + paymentId
                    + "\",\"status\":\"CREATED\",\"projectedDailyTotal\":{\"currency\":\"SGD\",\"amountMinor\":"
                    + projected + "}}";
            IDEM_RESPONSES.put(path + "|" + key, reply);
            sendJson(exchange, 201, reply);
            return;
        }
        if ("POST".equals(method) && path.endsWith(":complete")) {
            String paymentId = path.substring("/api/v1/payment-orders/".length(), path.length() - ":complete".length());
            PAYMENT_ORDERS.put(paymentId, "COMPLETED");
            DAILY_TOTAL.addAndGet(ORDER_AMOUNTS.getOrDefault(paymentId, 0L));
            String reply = "{\"paymentId\":\"" + paymentId + "\",\"status\":\"COMPLETED\"}";
            IDEM_RESPONSES.put(path + "|" + key, reply);
            sendJson(exchange, 200, reply);
            return;
        }
        if ("POST".equals(method) && path.endsWith(":reject")) {
            String paymentId = path.substring("/api/v1/payment-orders/".length(), path.length() - ":reject".length());
            PAYMENT_ORDERS.put(paymentId, "REJECTED");
            String reply = "{\"paymentId\":\"" + paymentId + "\",\"status\":\"REJECTED\"}";
            IDEM_RESPONSES.put(path + "|" + key, reply);
            sendJson(exchange, 200, reply);
            return;
        }
        if ("POST".equals(method) && "/api/v1/holds".equals(path)) {
            JsonNode req = JSON.readTree(body);
            String accountId = req.get("accountId").asString();
            long minor = req.get("amount").get("amountMinor").asLong();
            long avail = AVAILABLE_BALANCE.getOrDefault(accountId, 0L);
            if (minor > avail) {
                sendJson(exchange, 422, "{\"code\":\"INSUFFICIENT_FUNDS\",\"detail\":\"Insufficient funds\"}");
                return;
            }
            AVAILABLE_BALANCE.put(accountId, avail - minor);
            String holdId = "hld_" + HOLD_SEQ.incrementAndGet();
            HOLD_ACCOUNTS.put(holdId, accountId);
            HOLD_AMOUNTS.put(holdId, minor);
            String reply = "{\"holdId\":\"" + holdId + "\",\"status\":\"PLACED\",\"expiresAt\":\"2026-11-29T12:00:00Z\"}";
            IDEM_RESPONSES.put(path + "|" + key, reply);
            sendJson(exchange, 201, reply);
            return;
        }
        if ("POST".equals(method) && path.startsWith("/api/v1/holds/") && path.endsWith(":capture")) {
            String holdId = path.substring("/api/v1/holds/".length(), path.length() - ":capture".length());
            JsonNode req = JSON.readTree(body);
            String creditAccountId = req.get("creditAccountId").asString();
            String scheme = req.has("scheme") && !req.get("scheme").isNull()
                    ? req.get("scheme").asString() : "ONUS_TRANSFER";
            String debitAccountId = HOLD_ACCOUNTS.get(holdId);
            long minor = HOLD_AMOUNTS.getOrDefault(holdId, 0L);
            BOOKED_BALANCE.put(debitAccountId, BOOKED_BALANCE.get(debitAccountId) - minor);
            BOOKED_BALANCE.put(creditAccountId, BOOKED_BALANCE.getOrDefault(creditAccountId, 0L) + minor);
            AVAILABLE_BALANCE.put(creditAccountId, AVAILABLE_BALANCE.getOrDefault(creditAccountId, 0L) + minor);
            POSTED_SCHEMES.add(scheme);
            int seq = JOURNAL_SEQ.incrementAndGet();
            String reply = "{\"journalId\":\"jnl_" + seq + "\",\"postingScheme\":\"" + scheme
                    + "\",\"status\":\"POSTED\",\"coreSyncStatus\":\"SYNCED\",\"coreReference\":\"core_" + seq + "\"}";
            IDEM_RESPONSES.put(path + "|" + key, reply);
            sendJson(exchange, 200, reply);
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

    private static void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }
}
