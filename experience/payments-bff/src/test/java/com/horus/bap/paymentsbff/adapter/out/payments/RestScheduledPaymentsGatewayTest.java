package com.horus.bap.paymentsbff.adapter.out.payments;

import static org.assertj.core.api.Assertions.assertThat;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.domain.model.StandingInstruction;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** How a repeating payment of payments reads in the BFF: the masked name of payments is passed on, the creditor's own name never is. */
class RestScheduledPaymentsGatewayTest {

    private static final String PLAN = "{\"instructionId\":\"sti_01JZ9K3Q7M8T3V5R4N6P2B1CFA\",\"status\":\"ACTIVE\",\"paymentType\":\"SG_FAST_ACCOUNT\","
            + "\"debtorAccount\":{\"accountId\":\"100-200001-1\"},\"amount\":{\"currency\":\"SGD\",\"amountMinor\":50000},"
            + "\"creditor\":{\"kind\":\"ACCOUNT\",\"accountNumber\":\"0123456789\",\"name\":\"Tan Mei Ling\"},%s"
            + "\"recurrence\":{\"frequency\":\"MONTHLY\",\"interval\":1},\"nextOccurrence\":2,\"nextRun\":\"2027-02-01\"}";

    @Test
    void aPlanCarriesTheMaskedNameAndNoneWhenPaymentsHasNone() throws IOException {
        byte[] body = ("{\"data\":[" + PLAN.formatted("\"payeeName\":\"Tan M*** L***\",") + "," + PLAN.formatted("") + "]}")
                .getBytes(StandardCharsets.UTF_8);
        HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/v1/standing-instructions", ex -> {
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        server.start();
        try {
            List<StandingInstruction> plans = new RestScheduledPaymentsGateway(
                    RestClient.builder().baseUrl("http://localhost:" + server.getAddress().getPort()).build(), JsonMapper.builder().build(),
                    new ServiceTokenProvider(null, "c", null, RestClient.builder(), Clock.systemUTC())).list("bank-a", "C-1001");
            assertThat(plans).extracting(StandingInstruction::payeeName).containsExactly("Tan M*** L***", null);
            assertThat(plans.toString()).doesNotContain("Tan Mei Ling", "0123456789");
        } finally {
            server.stop(0);
        }
    }
}
