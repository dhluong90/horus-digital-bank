package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.OrderV2ProcessSteps;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import com.horus.bap.paymentprocess.application.service.OrderV2StepsService;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** Verifies every outbound HTTP call from step handlers and gateways carries a client-credentials token and instance X-Tenant-Id (W84b). */
class OutboundAuthTenantContractTest {

    record CapturedCall(String path, String auth, String tenant, String customer, String idempotencyKey, String body) {
    }

    @Test
    void everyStepAndGatewayCallSendsBearerTokenAndInstanceTenantId() throws IOException {
        List<CapturedCall> captured = new CopyOnWriteArrayList<>();
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/token", exchange -> {
            byte[] json = "{\"access_token\":\"svc-token-xyz\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, json.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(json);
            }
        });
        com.sun.net.httpserver.HttpHandler api = exchange -> {
            var h = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getPath();
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            captured.add(new CapturedCall(path, h.getFirst("Authorization"), h.getFirst("X-Tenant-Id"),
                    h.getFirst("X-Customer-Id"), h.getFirst("Idempotency-Key"), requestBody));
            String reply;
            if (path.startsWith("/api/v1/accounts/") && path.endsWith("/facts")) {
                reply = "{\"accountId\":\"acc_B1\",\"partyId\":\"C-2001\",\"currency\":\"SGD\",\"status\":\"ACTIVE\","
                        + "\"productCode\":\"SAVINGS\",\"restrictions\":[]}";
            } else if (path.endsWith("/payment-facts")) {
                reply = "{\"partyId\":\"C-2001\",\"fullName\":\"Bob\",\"status\":\"ACTIVE\",\"kycState\":\"CURRENT\","
                        + "\"segment\":\"RETAIL\",\"restricted\":false,\"channel\":\"PWA\"}";
            } else if (path.startsWith("/api/v1/payees/") && path.endsWith("/facts")) {
                reply = "{\"payeeId\":\"pye_1\",\"partyId\":\"C-2001\",\"newPayee\":false}";
            } else if (path.contains("/account-relationships/")) {
                reply = "{\"partyId\":\"C-2001\",\"accountId\":\"acc_B1\",\"linked\":true,"
                        + "\"relationshipType\":\"OWNER\",\"mandateType\":\"SINGLE\",\"canDebit\":true}";
            } else if ("/api/v1/alerts".equals(path)) {
                reply = "{\"alertId\":\"alt_1\",\"status\":\"SENT\"}";
            } else if ("/api/v1/limit-reservations".equals(path)) {
                reply = "{\"reservationId\":\"lim_01JD00000000000000000000L1\"}";
            } else if (path.startsWith("/api/v1/proxy-lookups/") && path.endsWith(":confirm")) {
                reply = "{\"lookupId\":\"pxl_1\",\"partyId\":\"C-2001\",\"proxyType\":\"MOBILE\","
                        + "\"proxyValue\":\"+6591234567\",\"bankCode\":\"HORUSSGSG\",\"accountNumber\":\"acc_B2\","
                        + "\"payeeNameMasked\":\"B***\",\"onUs\":true,\"status\":\"CONFIRMED\"}";
            } else if (path.startsWith("/api/v1/fast-participants/")) {
                reply = "{\"bankCode\":\"DBSSSGSG\",\"bankName\":\"DBS Bank Ltd\",\"bic\":\"DBSSSGSG\","
                        + "\"accountFormatRegex\":\"^[0-9]{10}$\",\"minLength\":10,\"maxLength\":10,\"active\":true}";
            } else if (path.startsWith("/api/v1/billers/")) {
                reply = "{\"billerCode\":\"SP-SERVICES\",\"billerName\":\"SP Services Ltd\",\"settlementMode\":\"ONUS\","
                        + "\"settlementAccountId\":\"acc_SP01\",\"settlementBankCode\":\"HORUSSGSG\","
                        + "\"referenceRegex\":\"^[0-9]{10}$\",\"status\":\"ACTIVE\"}";
            } else {
                reply = "{\"paymentId\":\"pmt_1\",\"status\":\"INITIATED\",\"hubPending\":false,"
                        + "\"projectedDailyTotal\":{\"currency\":\"SGD\",\"amountMinor\":20000}}";
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        };
        server.createContext("/api/v1/", api);
        server.createContext("/api/v2/", api);
        server.start();
        try {
            String base = "http://localhost:" + server.getAddress().getPort();
            DownstreamProperties props = new DownstreamProperties(base, base, base + "/token", "payment-process-svc",
                    "secret", Duration.ofSeconds(2), Duration.ofSeconds(5));
            ServiceTokenProvider tokens = new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(),
                    RestClient.builder(), Clock.systemUTC());

            var customers = new RestCustomerGateway(RestClient.builder(), props, tokens);
            var payments = new RestPaymentsGateway(RestClient.builder(), props, tokens);
            var accountFacts = new RestAccountFactsGateway(RestClient.builder(), props, tokens);
            var accounts = new RestAccountDirectory(accountFacts);
            var orders = new RestOrdersV2Gateway(RestClient.builder(), props, tokens);
            var steps = new OrderV2StepsService(orders, customers,
                    new OrderV2StepsService.HubWaitPolicy(Duration.ofSeconds(20), 3, Duration.ofMinutes(30),
                            Duration.ofSeconds(10), Duration.ofMinutes(1)), Clock.systemUTC());

            // 1. Account & customer lookups carry token + X-Tenant-Id
            assertThat(accounts.ownedAccount("bank-b", "C-2001", "acc_B1")).isPresent();
            assertThat(accounts.ownedAccount("bank-b", "C-9999", "acc_B1")).as("another customer's account").isEmpty();
            assertThat(customers.partyFacts("bank-b", "C-2001")).isPresent();
            assertThat(customers.accountRelationship("bank-b", "C-2001", "acc_B1").linked()).isTrue();
            assertThat(accountFacts.accountFacts("bank-b", "acc_B1")).isPresent();
            assertThat(customers.sendAlert("bank-b", "pmt_1:pay-notify-v1:alert:1",
                    new AlertCommand("C-2001", "PUSH", "COMPLETED", "PAYMENT_COMPLETED", "Sent",
                            Money.ofMinor("SGD", 20000L), "R***", "pmt_1")).alertId()).isEqualTo("alt_1");

            // 2. Every order step propagates the process instance tenantId (from the AdapterCall only).
            // Creating the order first reads the debtor's name from the customer service.
            OrderV2ProcessSteps.create(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "create-order", "pmt_1", "job-1", "att-1", "tok-1", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1", "paymentType", "OWN_TRANSFER", "customerId", "C-2001",
                            "debtorAccountId", "acc_B1", "creditorAccountId", "acc_B2", "endToEndId", "E2E1",
                            "currency", "SGD", "amountMinor", 20000L, "uetr", "7c9e6679-7425-40de-944b-e07fc1f90ae7")));

            OrderV2ProcessSteps.validate(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "validate-order", "pmt_1", "job-2", "att-2", "tok-2", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1")));

            OrderV2ProcessSteps.reserveLimit(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "reserve-limit", "pmt_1", "job-3", "att-3", "tok-3", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1", "customerId", "C-2001", "paymentType", "OWN_TRANSFER", "limitType", "OWN_TRANSFER",
                            "currency", "SGD", "amountMinor", 20000L,
                            "dailyLimit", io.github.dhluong90.bpm.expr.api.Money.ofMinor("SGD", 20_000_000L),
                            "limitChannel", "MOBILE")));

            // An instance started by the previous release runs its own definition version, which has no limitChannel input: the
            // reservation then carries no channel and payments checks every cap of the payment type (fail closed).
            OrderV2ProcessSteps.reserveLimit(steps).execute(new AdapterCall(
                    "bank-b", "inst-0", "reserve-limit", "pmt_0", "job-3b", "att-3b", "tok-3b", 1, Instant.now(),
                    Map.of("paymentId", "pmt_0", "customerId", "C-2001", "paymentType", "OWN_TRANSFER", "limitType", "OWN_TRANSFER",
                            "currency", "SGD", "amountMinor", 20000L,
                            "dailyLimit", io.github.dhluong90.bpm.expr.api.Money.ofMinor("SGD", 20_000_000L))));
            assertThat(captured).filteredOn(c -> "/api/v1/limit-reservations".equals(c.path())).last()
                    .satisfies(c -> assertThat(c.body()).doesNotContain("channel"));
            OrderV2ProcessSteps.authorise(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "authorise-order", "pmt_1", "job-4", "att-4", "tok-4", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1", "limitReservationId", "lim_01JD00000000000000000000L1")));

            // A tenantId variable naming another bank is refused before any call is made (#376).
            assertThat(OrderV2ProcessSteps.reject(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "reject-order", "pmt_1", "job-5", "att-5", "tok-5", 1, Instant.now(),
                    Map.of("tenantId", "bank-c", "paymentId", "pmt_1", "reasonCode", "LIMIT", "reasonMessage", "Over limit"))))
                    .isInstanceOfSatisfying(io.github.dhluong90.bpm.process.spi.AdapterResult.Failed.class,
                            f -> assertThat(f.errorCode()).isEqualTo("TENANT_MISMATCH"));

            assertThat(payments.confirmProxyLookup("bank-b", "pmt_1:pay-account-validation-v1:proxy:1", "pxl_1", "pmt_1"))
                    .isNotNull();
            assertThat(payments.fastParticipant("bank-b", "DBSSSGSG")).isPresent();
            assertThat(payments.biller("bank-b", "SP-SERVICES")).isPresent();

            // The payee-facts call names the payer: customer answers only for the payee of the party in X-Customer-Id.
            assertThat(customers.payeeFacts("bank-b", "C-2001", "pye_1")).isPresent();

            assertThat(captured).hasSize(16);
            assertThat(captured).allSatisfy(c -> assertThat(c.auth()).isEqualTo("Bearer svc-token-xyz"));
            assertThat(captured).allSatisfy(c -> assertThat(c.tenant()).isEqualTo("bank-b"));
            // Ownership is read from the core's account facts at payments (D-080), with the service's own identity only.
            assertThat(captured.get(0).path()).isEqualTo("/api/v1/accounts/acc_B1/facts");
            assertThat(captured.get(0).customer()).isNull();
            assertThat(captured.get(6).path()).endsWith("/payment-facts");
            assertThat(captured.get(7).path()).isEqualTo("/api/v2/payment-orders");
            assertThat(captured.get(15).path()).isEqualTo("/api/v1/payees/pye_1/facts");
            assertThat(captured.get(15).customer()).isEqualTo("C-2001");
            // The limit reservation names the channel, so payments applies the bank's MOBILE cap and its ALL cap (D-108).
            assertThat(captured).filteredOn(c -> "/api/v1/limit-reservations".equals(c.path())).first()
                    .satisfies(c -> assertThat(c.body()).contains("\"channel\":\"MOBILE\""));
            assertThat(List.of(5, 7, 8, 9, 10, 11)).allSatisfy(i -> assertThat(captured.get(i).idempotencyKey()).isNotBlank());
        } finally {
            server.stop(0);
        }
    }
}
