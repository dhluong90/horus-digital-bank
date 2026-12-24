package com.horus.bap.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.jwt.JWTClaimsSet;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bad tokens against payments over real HTTP (#131). The service runs its own decoder (the JWKS comes from {@link IssuerStub}), so
 * every refusal below goes through the production token checks and entry point. Each refusal carries the one generic text and no
 * reason, class name or stack trace.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
class PaymentsNegativeTokenTest {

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
    static final String CLIENT = "payment-process-svc";
    static final String SCOPES = "svc:payments.write svc:payments.read";
    static final String ORDERS = "/api/v1/payment-orders";

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void identityProviderUp() {
        IDP.down = false;
    }

    /** The payment process's service token: tenant bank-a, the payments scopes. */
    static JWTClaimsSet.Builder service() {
        return IssuerStub.claims(AUDIENCE, CLIENT, "bank-a", SCOPES);
    }

    static String order(String paymentId) {
        return """
                {"paymentId":"%s","paymentType":"INTERNAL_TRANSFER","partyId":"C-1001","debtorAccountId":"100-200001-1",
                 "creditorAccountId":"100-300001-5","instructedAmount":{"currency":"SGD","amountMinor":12345},
                 "remittanceInformation":"Dinner","uetr":"7c9e6679-7425-40de-944b-e07fc1f90ae7"}""".formatted(paymentId);
    }

    /** A payment id of the contract's shape: pmt_ and 26 upper-case letters or digits. */
    static String id(String suffix) {
        return "pmt_01JD" + "0".repeat(22 - suffix.length()) + suffix;
    }

    HttpResponse<String> get(String path, String authorization) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (authorization != null) {
            req.header("Authorization", authorization);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> create(String authorization, String key, String paymentId) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + ORDERS)).header("Content-Type", "application/json")
                .header("Idempotency-Key", key).POST(HttpRequest.BodyPublishers.ofString(order(paymentId)));
        if (authorization != null) {
            req.header("Authorization", authorization);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A read of an order that does not exist: a passing token gets 404, a refused one never reaches the lookup. */
    HttpResponse<String> probe(String authorization) throws Exception {
        return get(ORDERS + "/" + id("PROB"), authorization);
    }

    static JsonNode json(HttpResponse<String> res) {
        return JsonMapper.builder().build().readTree(res.body());
    }

    static void assertGeneric401(HttpResponse<String> res) {
        assertThat(res.statusCode()).as(res.body()).isEqualTo(401);
        assertThat(res.headers().firstValue("Content-Type")).hasValueSatisfying(v -> assertThat(v).startsWith("application/problem+json"));
        JsonNode body = json(res);
        assertThat(body.path("code").asString()).isEqualTo("UNAUTHENTICATED");
        assertThat(body.path("detail").asString()).isEqualTo("A valid token is required.");
        assertThat(body.path("instance").asString()).as("answered by the token check, not by an error page after a crash")
                .isEqualTo(res.request().uri().getPath());
        assertNoLeak(res);
    }

    static void assertNoLeak(HttpResponse<String> res) {
        // The correlation id is a random ULID; it may spell JWK or JWT by chance, so it is left out of the scan.
        String everything = (res.body() + " " + res.headers().map()).replaceAll("[0-9A-HJKMNP-TV-Z]{26}", "<ulid>");
        for (String word : IssuerStub.leakWords()) {
            assertThat(everything).as("the refusal must not say why").doesNotContain(word);
        }
    }

    String bearer(JWTClaimsSet claims) {
        return IssuerStub.bearer(IDP.sign(claims));
    }

    @Test
    void aGoodTokenPassesTheChecks() throws Exception {
        var res = probe(bearer(service().build()));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(404);
    }

    @Test
    void noTokenIsRefused() throws Exception {
        assertGeneric401(probe(null));
        assertGeneric401(probe("Bearer "));
        assertGeneric401(probe("Bearer not-a-token"));
        assertGeneric401(create(null, "k-none", id("NONE")));
    }

    @Test
    void anExpiredTokenIsRefused() throws Exception {
        var expired = IssuerStub.with(service(), c -> c.issueTime(Date.from(Instant.now().minusSeconds(900)))
                .expirationTime(Date.from(Instant.now().minusSeconds(300))));
        assertGeneric401(probe(bearer(expired)));
        assertGeneric401(create(bearer(expired), "k-exp", id("EXP")));
    }

    @Test
    void aTokenForAnotherAudienceIsRefused() throws Exception {
        for (List<String> aud : List.of(List.of("ledger"), List.of("customer-bff", "payments-bff"), List.of("payment-process"))) {
            assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.audience(aud)))));
        }
    }

    @Test
    void aTokenWithABlankOrNoAudienceIsRefused() throws Exception {
        assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.audience("")))));
        assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.audience(" ")))));
        assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.audience((String) null)))));
    }

    @Test
    void aTokenFromAnotherIssuerIsRefused() throws Exception {
        assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.issuer("http://evil.example/realms/horus-bank")))));
        assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.issuer(null)))));
    }

    @Test
    void aTokenFromAClientNotAllowedHereIsRefused() throws Exception {
        for (String azp : List.of("customer-pwa", "customer-bff", "ledger-svc")) {
            assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.claim("azp", azp)))));
        }
        assertGeneric401(probe(bearer(IssuerStub.with(service(), c -> c.claim("azp", null)))));
    }

    @Test
    void aForgedSignatureIsRefused() throws Exception {
        assertGeneric401(probe(IssuerStub.bearer(IDP.forge(service().build()))));
        assertGeneric401(probe(IssuerStub.bearer(IDP.signWithUnknownKey(service().build()))));
        String[] parts = IDP.sign(service().build()).split("\\.");
        String otherPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                IssuerStub.with(service(), c -> c.claim("tenant_id", "bank-b")).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertGeneric401(probe("Bearer " + parts[0] + "." + otherPayload + "." + parts[2]));
    }

    @Test
    void anUnsignedTokenIsRefused() throws Exception {
        assertGeneric401(probe(IssuerStub.bearer(new com.nimbusds.jwt.PlainJWT(service().build()).serialize())));
    }

    @Test
    void aTokenFromAnotherTenantDoesNotSeeTheFirstTenantsOrder() throws Exception {
        String paymentId = id("TENA");
        var created = create(bearer(service().build()), "k-tenant", paymentId);
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        var own = get(ORDERS + "/" + paymentId, bearer(service().build()));
        assertThat(own.statusCode()).as(own.body()).isEqualTo(200);
        assertThat(json(own).path("instructedAmount").path("amountMinor").asLong()).isEqualTo(12345L);

        String bankB = bearer(IssuerStub.with(service(), c -> c.claim("tenant_id", "bank-b")));
        var other = get(ORDERS + "/" + paymentId, bankB);
        assertThat(other.statusCode()).as(other.body()).isEqualTo(404);
        assertThat(other.body()).doesNotContain("12345").doesNotContain("100-200001-1");
        // The same idempotency key in the other tenant is a new request, not a replay of the first tenant's answer.
        var replay = create(bankB, "k-tenant", id("TENB"));
        assertThat(replay.body()).doesNotContain(paymentId);
    }

    @Test
    void aServiceTokenCannotNameTheFirstTenantInAHeader() throws Exception {
        String paymentId = id("HDRA");
        assertThat(create(bearer(service().build()), "k-hdr", paymentId).statusCode()).isEqualTo(201);
        String bankB = bearer(IssuerStub.claims(AUDIENCE, CLIENT, "bank-b", SCOPES + " svc:on-behalf").build());
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + ORDERS + "/" + paymentId)).GET()
                .header("Authorization", bankB).header("X-Tenant-Id", "bank-a").build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isEqualTo(403);
        assertThat(json(res).path("code").asString()).isEqualTo("TENANT_FORBIDDEN");
        assertThat(res.body()).doesNotContain("12345");
    }

    @Test
    void aMissingOrWrongScopeIsForbidden() throws Exception {
        for (String scope : List.of("", "openid", "svc:ledger.read", "payments:read", "payments:write", "svc:payments.reader")) {
            var res = probe(bearer(IssuerStub.with(service(), c -> c.claim("scope", scope))));
            assertThat(res.statusCode()).as(scope + ": " + res.body()).isEqualTo(403);
            assertThat(json(res).path("code").asString()).isEqualTo("FORBIDDEN");
            assertThat(json(res).path("detail").asString()).isEqualTo("The token does not allow this operation.");
            assertNoLeak(res);
        }
        assertThat(probe(bearer(IssuerStub.with(service(), c -> c.claim("scope", null)))).statusCode()).isEqualTo(403);
        // Read only cannot write.
        var readOnly = create(bearer(IssuerStub.with(service(), c -> c.claim("scope", "svc:payments.read"))), "k-ro",
                id("RO"));
        assertThat(readOnly.statusCode()).as(readOnly.body()).isEqualTo(403);
        assertNoLeak(readOnly);
    }

    @Test
    void aKeySetOutageIsAServiceErrorWithRetryAfter() throws Exception {
        IDP.down = true;
        var res = probe(IssuerStub.bearer(IDP.signWithUnknownKey(service().build())));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(503);
        assertThat(json(res).path("code").asString()).isEqualTo("IDENTITY_UNAVAILABLE");
        assertThat(json(res).path("detail").asString()).isEqualTo("Sign-in cannot be checked right now. Try again shortly.");
        assertThat(json(res).path("instance").asString()).isEqualTo(res.request().uri().getPath());
        assertThat(res.headers().firstValue("Retry-After")).hasValue("5");
        assertNoLeak(res);
    }

    @Test
    void aBlankAudienceSettingStopsTheStart() {
        for (String blank : List.of("", " ")) {
            assertThatThrownBy(() -> new SpringApplicationBuilder(PaymentsApplication.class).web(WebApplicationType.SERVLET)
                    .run("--server.port=0", "--horus.events.relay-enabled=false", "--spring.kafka.admin.fail-fast=false",
                            "--spring.datasource.url=" + POSTGRES.getJdbcUrl() + "&currentSchema=payments",
                            "--spring.datasource.username=" + POSTGRES.getUsername(), "--spring.datasource.password=" + POSTGRES.getPassword(),
                            "--horus.security.jwks-uri=" + IDP.jwksUri(), "--horus.security.audience=" + blank).close())
                    .rootCause().hasMessageContaining("OIDC_AUDIENCE");
        }
    }
}
