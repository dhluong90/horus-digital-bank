package com.horus.bap.edgegateway.ratelimit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

/** Budgets of one address, which several customers may share: 2 commands, 3 reads and 2 log-outs a minute. */
class RateLimitFilterTest {

    private static final String LOG_OUT = "/v1/sessions/current";

    private final RateLimitFilter filter = new RateLimitFilter(2, 3, 2);
    private final AtomicInteger passed = new AtomicInteger();

    private MockServerWebExchange send(HttpMethod method, String path) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest.method(method, path).remoteAddress(new InetSocketAddress("192.0.2.7", 40000)));
        filter.filter(exchange, x -> {
            passed.incrementAndGet();
            return Mono.empty();
        }).block();
        return exchange;
    }

    private void refused(MockServerWebExchange exchange) {
        assertEquals(HttpStatus.TOO_MANY_REQUESTS, exchange.getResponse().getStatusCode());
        assertNotNull(exchange.getResponse().getHeaders().getFirst("Retry-After"));
    }

    @Test
    void aUsedUpReadOrCommandBudgetDoesNotRefuseALogOut() {
        for (int i = 0; i < 3; i++) {
            send(HttpMethod.GET, "/v1/home");
        }
        refused(send(HttpMethod.GET, "/v1/home"));
        send(HttpMethod.POST, "/v1/payments");
        send(HttpMethod.POST, "/v1/payments");
        refused(send(HttpMethod.POST, "/v1/payments"));
        assertEquals(5, passed.get());

        send(HttpMethod.DELETE, LOG_OUT);

        assertEquals(6, passed.get(), "the log-out reached the BFF");
    }

    @Test
    void aFloodOfLogOutsIsStoppedAndLeavesTheReadsAlone() {
        for (int i = 0; i < 10; i++) {
            var answer = send(HttpMethod.DELETE, LOG_OUT);
            if (i >= 2) {
                refused(answer);
            }
        }
        assertEquals(2, passed.get());

        send(HttpMethod.GET, "/v1/home");
        assertEquals(3, passed.get(), "log-outs do not use up the read budget");
    }

    /** Many customers can share one address, and the app tries a failed log-out again. */
    @Test
    void sixtyLogOutsAMinutePassUnlessTheBankSetsAnotherNumber() throws Exception {
        var environment = new StandardEnvironment();
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml")).forEach(environment.getPropertySources()::addLast);
        assertEquals("60", environment.getProperty("edge.rate-limit.log-outs-per-minute"));
    }

    @Test
    void onlyTheLogOutItselfHasThatBudget() {
        for (int i = 0; i < 3; i++) {
            send(HttpMethod.GET, LOG_OUT);
        }
        refused(send(HttpMethod.DELETE, "/v1/payments/payees/pye_1"));
        refused(send(HttpMethod.DELETE, "/v1/sessions/other"));
        assertEquals(3, passed.get());
    }
}
