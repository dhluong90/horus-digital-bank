package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreLiens;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** What is sent to core-acl 1.2.0 for a Money Lock lien, and how its answers map. */
class RestCoreLiensTest {

    private HttpServer server;
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<String> key = new AtomicReference<>();
    private final AtomicReference<String> tenant = new AtomicReference<>();
    private final AtomicReference<String> body = new AtomicReference<>();

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private CoreLiens serve(int status, String answer) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            path.set(ex.getRequestMethod() + " " + ex.getRequestURI());
            key.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            tenant.set(ex.getRequestHeaders().getFirst(ServiceTokenProvider.TENANT_HEADER));
            body.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) {
                ex.getResponseBody().write(bytes);
            }
            ex.close();
        });
        server.start();
        return new RestCoreLiens(RestClient.builder(), "http://localhost:" + server.getAddress().getPort(), Duration.ofSeconds(1),
                Duration.ofSeconds(2), new ServiceTokenProvider(null, "payments-svc", null, RestClient.builder(), Clock.systemUTC()),
                JsonMapper.builder().build());
    }

    @Test
    void placeSendsTheLockIdAsReferenceAndTheStepUpRestrictionWithTheKey() throws Exception {
        CoreLiens liens = serve(201, "{\"lienId\":\"LIN-000001\",\"status\":\"ACTIVE\"}");
        CoreLiens.PlaceOutcome out = liens.place("bank-a", "lck_1", "100-200001-1", Money.ofMinor("SGD", 500_000), "STEP_UP", "lien-lck_1");
        assertThat(out).isEqualTo(new CoreLiens.Placed("LIN-000001"));
        assertThat(path.get()).isEqualTo("POST /core/v1/liens");
        assertThat(key.get()).isEqualTo("lien-lck_1");
        assertThat(tenant.get()).isEqualTo("bank-a");
        assertThat(body.get()).contains("\"reference\":\"lck_1\"").contains("\"releaseRestriction\":\"STEP_UP\"")
                .contains("\"reason\":\"MONEY_LOCK\"").contains("\"amountMinor\":500000");
    }

    @Test
    void insufficientFundsIsARefusalAndAServerErrorIsUnavailable() throws Exception {
        CoreLiens refused = serve(422, "{\"code\":\"CORE_INSUFFICIENT_FUNDS\"}");
        assertThat(refused.place("bank-a", "lck_1", "100-200001-1", Money.ofMinor("SGD", 1), "STEP_UP", "k"))
                .isEqualTo(new CoreLiens.Refused("INSUFFICIENT_FUNDS"));
        server.stop(0);
        CoreLiens broken = serve(503, "{}");
        assertThatThrownBy(() -> broken.place("bank-a", "lck_1", "100-200001-1", Money.ofMinor("SGD", 1), "STEP_UP", "k"))
                .isInstanceOf(CoreUnavailable.class);
    }

    @Test
    void releaseNamesTheRestrictionAndAnExpiredLienCountsAsFree() throws Exception {
        CoreLiens ok = serve(200, "{\"lienId\":\"LIN-000001\",\"status\":\"RELEASED\"}");
        assertThat(ok.release("bank-a", "LIN-000001", "STEP_UP")).isTrue();
        assertThat(path.get()).isEqualTo("POST /core/v1/liens/LIN-000001:release");
        assertThat(body.get()).isEqualTo("{\"satisfiedRestriction\":\"STEP_UP\"}");
        server.stop(0);
        CoreLiens expired = serve(409, "{\"code\":\"CORE_LIEN_STATE_CONFLICT\"}");
        assertThat(expired.release("bank-a", "LIN-000001", "STEP_UP")).isFalse();
        server.stop(0);
        CoreLiens notMet = serve(422, "{\"code\":\"CORE_LIEN_RESTRICTION_NOT_MET\"}");
        assertThatThrownBy(() -> notMet.release("bank-a", "LIN-000001", "BRANCH")).isInstanceOf(CoreUnavailable.class);
    }

    @Test
    void listReadsTheLiensOfTheAccount() throws Exception {
        CoreLiens liens = serve(200, """
                {"data":[{"lienId":"LIN-000001","reference":"lck_1","status":"ACTIVE","amount":{"currency":"SGD","amountMinor":500000}},
                         {"lienId":"LIN-000002","reference":"lck_0","status":"RELEASED","amount":{"currency":"SGD","amountMinor":100}}]}""");
        assertThat(liens.list("bank-a", "100-200001-1")).containsExactly(
                new CoreLiens.Lien("LIN-000001", "lck_1", Money.ofMinor("SGD", 500_000), "ACTIVE"),
                new CoreLiens.Lien("LIN-000002", "lck_0", Money.ofMinor("SGD", 100), "RELEASED"));
        assertThat(path.get()).startsWith("GET /core/v1/liens?accountId=100-200001-1");
    }

    /** core-acl 1.2.0 listCoreLiens refuses a limit above 50 with 422; asking for more made every read of a locked account fail. */
    @Test
    void listAsksForNoMoreThanTheCoreLetsItRead() throws Exception {
        CoreLiens liens = serve(200, "{\"data\":[]}");
        liens.list("bank-a", "100-200001-1");
        String query = path.get().substring(path.get().indexOf('?') + 1);
        int limit = java.util.Arrays.stream(query.split("&")).filter(p -> p.startsWith("limit="))
                .mapToInt(p -> Integer.parseInt(p.substring("limit=".length()))).findFirst().orElse(20);
        assertThat(limit).isBetween(1, 50);
    }
}
