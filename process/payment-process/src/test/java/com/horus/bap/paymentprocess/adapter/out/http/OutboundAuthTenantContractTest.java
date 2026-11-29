package com.horus.bap.paymentprocess.adapter.out.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.in.process.PaymentProcessSteps;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import com.horus.bap.paymentprocess.application.service.PaymentService;
import com.sun.net.httpserver.HttpServer;
import io.github.dhluong90.bpm.process.spi.AdapterCall;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/** Verifies every outbound HTTP call from step handlers and gateways carries a client-credentials token and instance X-Tenant-Id (W84b). */
class OutboundAuthTenantContractTest {

    record CapturedCall(String path, String auth, String tenant, String customer, String idempotencyKey) {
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
        server.createContext("/api/v1/", exchange -> {
            var h = exchange.getRequestHeaders();
            String path = exchange.getRequestURI().getPath();
            captured.add(new CapturedCall(path, h.getFirst("Authorization"), h.getFirst("X-Tenant-Id"),
                    h.getFirst("X-Customer-Id"), h.getFirst("Idempotency-Key")));
            String reply;
            if ("/api/v1/accounts".equals(path)) {
                reply = "{\"data\":[{\"accountId\":\"acc_01JD00000000000000000000B1\",\"currency\":\"SGD\"}]}";
            } else if (path.startsWith("/api/v1/accounts/") && path.endsWith("/facts")) {
                reply = "{\"accountId\":\"acc_B1\",\"partyId\":\"C-2001\",\"currency\":\"SGD\",\"status\":\"ACTIVE\","
                        + "\"productCode\":\"SAVINGS\",\"restrictions\":[]}";
            } else if (path.endsWith("/payment-facts")) {
                reply = "{\"partyId\":\"C-2001\",\"fullName\":\"Bob\",\"status\":\"ACTIVE\",\"kycState\":\"CURRENT\","
                        + "\"segment\":\"RETAIL\",\"restricted\":false,\"channel\":\"PWA\"}";
            } else if (path.contains("/account-relationships/")) {
                reply = "{\"partyId\":\"C-2001\",\"accountId\":\"acc_B1\",\"linked\":true,"
                        + "\"relationshipType\":\"OWNER\",\"mandateType\":\"SINGLE\",\"canDebit\":true}";
            } else if ("/api/v1/alerts".equals(path)) {
                reply = "{\"alertId\":\"alt_1\",\"status\":\"SENT\"}";
            } else if ("/api/v1/holds".equals(path)) {
                reply = "{\"holdId\":\"hld_01JD0000000000000000000H01\"}";
            } else if (path.endsWith(":capture")) {
                reply = "{\"journalId\":\"jnl_01JD0000000000000000000J01\"}";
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
                reply = "{\"paymentId\":\"pmt_1\",\"status\":\"CREATED\",\"projectedDailyTotal\":{\"currency\":\"SGD\",\"amountMinor\":20000}}";
            }
            byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        try {
            String base = "http://localhost:" + server.getAddress().getPort();
            DownstreamProperties props = new DownstreamProperties(base, base, base, base + "/token", "payment-process-svc",
                    "secret", Duration.ofSeconds(2), Duration.ofSeconds(5));
            ServiceTokenProvider tokens = new ServiceTokenProvider(props.tokenUri(), props.clientId(), props.clientSecret(),
                    RestClient.builder(), Clock.systemUTC());
            var accounts = new RestAccountDirectory(RestClient.builder(), props, tokens);
            var customers = new RestCustomerGateway(RestClient.builder(), props, tokens);
            var payments = new RestPaymentsGateway(RestClient.builder(), props, tokens);
            var ledger = new RestLedgerGateway(RestClient.builder(), props, tokens);
            var steps = new PaymentService(null, null, accounts, payments, ledger, null,
                    () -> "pmt_1", Clock.systemUTC(), ZoneId.of("Asia/Singapore"));

            // 1. Account & customer lookups carry token + X-Tenant-Id
            assertThat(accounts.accountsOf("bank-b", "C-2001")).hasSize(1);
            assertThat(customers.partyFacts("bank-b", "C-2001")).isPresent();
            assertThat(customers.accountRelationship("bank-b", "C-2001", "acc_B1").linked()).isTrue();
            assertThat(ledger.accountFacts("bank-b", "acc_B1")).isPresent();
            assertThat(customers.sendAlert("bank-b", "pmt_1:pay-notify-v1:alert:1",
                    new AlertCommand("C-2001", "PUSH", "COMPLETED", "PAYMENT_COMPLETED", "Sent",
                            Money.ofMinor("SGD", 20000L), "R***", "pmt_1")).alertId()).isEqualTo("alt_1");

            // 2. Every step adapter propagates process instance tenantId (from AdapterCall or tenantId variable)
            PaymentProcessSteps.createOrder(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "create-order", "pmt_1", "job-1", "att-1", "tok-1", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1", "paymentType", "INTERNAL_TRANSFER", "customerId", "C-2001",
                            "debtorAccountId", "acc_B1", "creditorAccountId", "acc_B2",
                            "currency", "SGD", "amountMinor", 20000L, "uetr", "7c9e6679-7425-40de-944b-e07fc1f90ae7")));

            PaymentProcessSteps.placeHold(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "place-hold", "pmt_1", "job-2", "att-2", "tok-2", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1", "debtorAccountId", "acc_B1", "currency", "SGD", "amountMinor", 20000L)));

            PaymentProcessSteps.capture(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "capture", "pmt_1", "job-3", "att-3", "tok-3", 1, Instant.now(),
                    Map.of("holdId", "hld_01JD0000000000000000000H01", "creditorAccountId", "acc_B2")));

            PaymentProcessSteps.completeOrder(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "complete-order", "pmt_1", "job-4", "att-4", "tok-4", 1, Instant.now(),
                    Map.of("paymentId", "pmt_1", "holdId", "hld_01JD0000000000000000000H01",
                            "journalId", "jnl_01JD0000000000000000000J01")));

            PaymentProcessSteps.rejectOrder(steps).execute(new AdapterCall(
                    "bank-b", "inst-1", "reject-order", "pmt_1", "job-5", "att-5", "tok-5", 1, Instant.now(),
                    Map.of("tenantId", "bank-c", "paymentId", "pmt_1", "reasonCode", "LIMIT", "reasonMessage", "Over limit")));

            assertThat(payments.confirmProxyLookup("bank-b", "pmt_1:pay-account-validation-v1:proxy:1", "pxl_1", "pmt_1"))
                    .isNotNull();
            assertThat(payments.fastParticipant("bank-b", "DBSSSGSG")).isPresent();
            assertThat(payments.biller("bank-b", "SP-SERVICES")).isPresent();

            assertThat(captured).hasSize(13);
            assertThat(captured).allSatisfy(c -> assertThat(c.auth()).isEqualTo("Bearer svc-token-xyz"));
            assertThat(captured.subList(0, 9)).allSatisfy(c -> assertThat(c.tenant()).isEqualTo("bank-b"));
            assertThat(captured.get(0).customer()).isEqualTo("C-2001");
            assertThat(captured.get(9).tenant()).isEqualTo("bank-c");
            assertThat(captured.subList(10, 13)).allSatisfy(c -> assertThat(c.tenant()).isEqualTo("bank-b"));
            assertThat(captured.subList(4, 11)).allSatisfy(c -> assertThat(c.idempotencyKey()).isNotBlank());
        } finally {
            server.stop(0);
        }
    }
}
