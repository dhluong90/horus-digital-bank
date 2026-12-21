package com.horus.bap.payments.adapter.out.acl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.PaymentHub.HubDown;
import com.horus.bap.payments.application.port.out.PaymentHub.HubTimeout;
import com.horus.bap.payments.application.port.out.PaymentHub.QuoteOutcome;
import com.horus.bap.payments.application.port.out.PaymentHub.QuoteRefused;
import com.horus.bap.payments.application.port.out.PaymentHub.QuoteRequest;
import com.horus.bap.payments.application.port.out.PaymentHub.Quoted;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** The hub's firm quote for Satish's USD 1,000 (#333): what is asked, what is read, and what a refusal or a silence means. */
class RestPaymentHubQuoteTest {

    final RestClient.Builder builder = RestClient.builder().baseUrl("http://payment-hub-acl");
    final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    final RestPaymentHub hub = new RestPaymentHub(builder.build(),
            new ServiceTokenProvider("", "payments-svc", "", RestClient.builder(), Clock.systemUTC()), JsonMapper.builder().build());

    static final QuoteRequest USD_1000 = new QuoteRequest("SWIFT", Money.ofMinor("USD", 100_000), "SGD", "C-1001", "100-200001-1");

    @Test
    void aQuoteIsAskedOnceWithNoIdempotencyKeyAndReadWithItsThreeFeeOptions() {
        server.expect(requestTo("http://payment-hub-acl/hub/v1/fx-quotes")).andExpect(headerDoesNotExist("Idempotency-Key"))
                .andExpect(jsonPath("$.serviceLevel").value("SWIFT")).andExpect(jsonPath("$.amount.amountMinor").value(100000))
                .andExpect(jsonPath("$.customerId").value("C-1001"))
                .andRespond(withSuccess("""
                        {"quoteId":"fxq_1","serviceLevel":"SWIFT","amount":{"currency":"USD","amountMinor":100000},
                         "rate":{"value":"1.3412"},"convertedAmount":{"currency":"SGD","amountMinor":134120},
                         "displayRate":{"baseCurrency":"USD","quoteCurrency":"SGD","value":"1.3412"},
                         "feeOptions":[{"chargeBearer":"OUR","fee":{"currency":"SGD","amountMinor":3500},"total":{"currency":"SGD","amountMinor":137620}},
                                       {"chargeBearer":"BEN","fee":{"currency":"SGD","amountMinor":0},"total":{"currency":"SGD","amountMinor":134120},"estimate":true}],
                         "quotedAt":"2026-12-21T01:00:00Z","expiresAt":"2026-12-21T01:01:00Z"}""", MediaType.APPLICATION_JSON));

        QuoteOutcome out = hub.requestFxQuote("bank-a", USD_1000);

        var q = ((Quoted) out).quote();
        assertThat(q.quoteId()).isEqualTo("fxq_1");
        assertThat(q.rate()).isEqualTo("1.3412");
        assertThat(q.convertedAmount()).isEqualTo(Money.ofMinor("SGD", 134_120));
        assertThat(q.feeOptions()).hasSize(2);
        assertThat(q.feeOptions().get(0).orderBearer()).isEqualTo("DEBT");
        assertThat(q.feeOptions().get(1).orderBearer()).isEqualTo("CRED");
        assertThat(q.feeOptions().get(1).estimate()).isTrue();
        server.verify();
    }

    @Test
    void aRefusalOfTheHubIsAnAnswerAndASilenceIsATimeoutOrAnOutage() {
        server.expect(requestTo("http://payment-hub-acl/hub/v1/fx-quotes")).andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON).body("{\"code\":\"CORRIDOR_CAP_EXCEEDED\",\"detail\":\"Over the cap.\"}"));
        assertThat(hub.requestFxQuote("bank-a", USD_1000)).isEqualTo(new QuoteRefused("CORRIDOR_CAP_EXCEEDED", "Over the cap."));

        server.reset();
        server.expect(requestTo("http://payment-hub-acl/hub/v1/fx-quotes")).andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT));
        assertThatThrownBy(() -> hub.requestFxQuote("bank-a", USD_1000)).isInstanceOf(HubTimeout.class);

        server.reset();
        server.expect(requestTo("http://payment-hub-acl/hub/v1/fx-quotes")).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        assertThatThrownBy(() -> hub.requestFxQuote("bank-a", USD_1000)).isInstanceOf(HubDown.class);

        server.reset();
        server.expect(requestTo("http://payment-hub-acl/hub/v1/fx-quotes")).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> hub.requestFxQuote("bank-a", USD_1000)).as("a quote with no id is no quote").isInstanceOf(HubDown.class);
    }
}
