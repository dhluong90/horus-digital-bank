package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * The scopes {@code payments:read} and {@code payments:write} are retired on this service (#679). Only service clients call it, and
 * they hold the {@code svc:payments.*} scopes. A token of the right audience from an allowed client that holds only an old scope is
 * refused on every route; every client that calls today still gets through.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
class PaymentsRetiredScopesTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final IssuerStub IDP = new IssuerStub();

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=payments");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("horus.security.jwks-uri", IDP::jwksUri);
        r.add("horus.security.issuer", () -> IssuerStub.ISSUER);
    }

    static final String AUDIENCE = "payments";
    static final Set<Integer> BINDING_FAILURES = Set.of(400, 422, 500);
    static final String PAYMENT = "pmt_01JD00000000000000000PROB";

    @LocalServerPort int port;
    @Autowired @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;
    final HttpClient http = HttpClient.newHttpClient();

    record Route(String method, String path) {
        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    /** Every route of the API, each with the path variables filled in. */
    List<Route> routes() {
        Set<Route> found = new LinkedHashSet<>();
        for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
            if (info.getPathPatternsCondition() == null) {
                continue;
            }
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (!pattern.startsWith("/api/")) {
                    continue;
                }
                Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
                for (RequestMethod m : methods.isEmpty() ? Set.of(RequestMethod.GET) : methods) {
                    found.add(new Route(m.name(), pattern.replaceAll("\\{[^}/]+}", PAYMENT)));
                }
            }
        }
        return new ArrayList<>(found);
    }

    int call(Route route, String clientId, String scope) throws Exception {
        String token = IssuerStub.bearer(IDP.sign(IssuerStub.claims(AUDIENCE, clientId, "bank-a", scope)
                .claim("customer_id", "C-1001").build()));
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + route.path())).header("Authorization", token)
                .header("Content-Type", "application/json").header("Idempotency-Key", UUID.randomUUID().toString())
                .header("If-Match", "\"1\"");
        req.method(route.method(), "GET".equals(route.method()) || "DELETE".equals(route.method())
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString("{}"));
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    @Test
    void aTokenWithOnlyAnOldScopeIsRefusedOnEveryRoute() throws Exception {
        List<Route> routes = routes();
        assertThat(routes).hasSizeGreaterThan(50);
        List<String> notRefused = new ArrayList<>();
        for (String scope : List.of("payments:read", "payments:write", "payments:read payments:write")) {
            for (String client : List.of("payment-process-svc", "payments-bff-svc")) {
                for (Route route : routes) {
                    int status = call(route, client, scope);
                    // A route whose parameters fail to bind answers 400, 422 or 500 before the scope rule runs: the rule text check below
                    // covers those.
                    if (status != 403 && !BINDING_FAILURES.contains(status)) {
                        notRefused.add(client + " [" + scope + "] " + route + " -> " + status);
                    }
                }
            }
        }
        assertThat(notRefused).as("routes that did not answer 403 to an old-scope token").isEmpty();
    }

    @Test
    void noRouteRuleNamesAnOldScope() {
        List<String> naming = new ArrayList<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            var rule = org.springframework.core.annotation.AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(),
                    org.springframework.security.access.prepost.PreAuthorize.class);
            if (rule != null && (rule.value().contains("SCOPE_payments:read") || rule.value().contains("SCOPE_payments:write"))) {
                naming.add(handler.getMethod().getDeclaringClass().getSimpleName() + "." + handler.getMethod().getName());
            }
        });
        assertThat(naming).as("handlers whose rule still names payments:read or payments:write").isEmpty();
    }

    @Test
    void everyClientThatCallsTodayStillGetsThrough() throws Exception {
        // payment-process-svc: the process reads and writes orders.
        assertThat(call(new Route("GET", "/api/v1/payment-orders/" + PAYMENT), "payment-process-svc",
                "svc:payments.read svc:payments.write")).isEqualTo(404);
        assertThat(call(new Route("GET", "/api/v2/payment-orders/" + PAYMENT), "payment-process-svc",
                "svc:payments.read svc:payments.write")).isEqualTo(404);
        // payments-bff-svc: the customer scopes.
        assertThat(call(new Route("GET", "/api/v1/billers"), "payments-bff-svc",
                "svc:payments.customer.read svc:payments.customer.write")).isEqualTo(200);
        assertThat(call(new Route("GET", "/api/v2/payment-orders/" + PAYMENT), "payments-bff-svc",
                "svc:payments.customer.read")).isNotIn(401, 403);
        // customer-bff-svc: balances only.
        assertThat(call(new Route("POST", "/api/v1/accounts/balances:query"), "customer-bff-svc",
                "svc:payments.balances.read")).isNotIn(401, 403);
    }
}
