package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts;
import com.horus.bap.payments.domain.model.AccountFacts;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

/**
 * Satish locks S$3,000.00 of S$3,949.80 on Everyday. The core then lists LIEN_PRESENT among the account's restrictions. It is a note
 * for internal callers, not a block: the account can still pay what is not locked, so it must not read as a restriction downstream.
 */
class RestCoreAccountsFactsTest {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    private CoreAccounts serve(String restrictions) throws IOException {
        String json = "{\"accountId\":\"100-200001-1\",\"customerId\":\"C-1001\",\"productCode\":\"EVERYDAY\",\"currency\":\"SGD\","
                + "\"status\":\"ACTIVE\",\"restrictions\":" + restrictions + ","
                + "\"balance\":{\"currency\":\"SGD\",\"amountMinor\":394980},\"availableBalance\":{\"currency\":\"SGD\",\"amountMinor\":94980}}";
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/", ex -> {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        return new RestCoreAccounts(RestClient.builder(), "http://localhost:" + server.getAddress().getPort(), Duration.ofSeconds(1),
                Duration.ofSeconds(2), new ServiceTokenProvider(null, "payments-svc", null, RestClient.builder(), Clock.systemUTC()),
                Clock.systemUTC());
    }

    @Test
    void aLienOnTheAccountIsNotARestrictionOnPayingFromIt() throws Exception {
        AccountFacts facts = serve("[\"LIEN_PRESENT\"]").facts("bank-a", "100-200001-1").orElseThrow();
        assertThat(facts.restrictions()).isEmpty();
    }

    @Test
    void aRealBlockStillShowsBesideALien() throws Exception {
        AccountFacts facts = serve("[\"LIEN_PRESENT\",\"DEBIT_BLOCKED\"]").facts("bank-a", "100-200001-1").orElseThrow();
        assertThat(facts.restrictions()).containsExactly("DEBIT_BLOCKED");
    }
}
