package com.horus.bap.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bad tokens against the ledger over real HTTP (#131). The service runs its own decoder (the JWKS comes from {@link IssuerStub}), so
 * every refusal below goes through the production token checks and entry point. Each refusal carries the one generic text and no
 * reason, class name or stack trace.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"horus.events.relay-enabled=false", "spring.kafka.admin.fail-fast=false"})
class LedgerNegativeTokenTest {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    static final IssuerStub IDP = new IssuerStub();

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> POSTGRES.getJdbcUrl() + "&currentSchema=ledger");
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.flyway.locations", () -> "classpath:db/migration,classpath:db/seed");
        r.add("horus.security.jwks-uri", IDP::jwksUri);
        r.add("horus.security.issuer", () -> IssuerStub.ISSUER);
    }

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        FakeCore fakeCore() {
            return new FakeCore();
        }
    }

    static final String AUDIENCE = "ledger";
    static final String CLIENT = "customer-bff-svc";
    static final String SATISH_EVERYDAY = "100-200001-1";
    static final String READ = "svc:ledger.read";

    @LocalServerPort int port;
    @org.springframework.beans.factory.annotation.Autowired FakeCore core;
    final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void identityProviderUp() {
        IDP.down = false;
        core.reset();
    }

    /** Satish's own token, as the customer BFF exchanges it: tenant bank-a, customer C-1001. */
    static com.nimbusds.jwt.JWTClaimsSet.Builder satish() {
        return IssuerStub.claims(AUDIENCE, CLIENT, "bank-a", READ).claim("customer_id", "C-1001");
    }

    HttpResponse<String> getAccounts(String authorization) throws Exception {
        return get("/api/v1/accounts", authorization);
    }

    HttpResponse<String> get(String path, String authorization) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (authorization != null) {
            req.header("Authorization", authorization);
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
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

    @Test
    void aGoodTokenReadsSatishsAccounts() throws Exception {
        var res = getAccounts(IssuerStub.bearer(IDP.sign(satish().build())));
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(json(res).path("data").size()).isEqualTo(2);
    }

    @Test
    void noTokenIsRefused() throws Exception {
        assertGeneric401(getAccounts(null));
        assertGeneric401(getAccounts("Bearer "));
        assertGeneric401(getAccounts("Bearer not-a-token"));
    }

    @Test
    void anExpiredTokenIsRefused() throws Exception {
        var expired = IssuerStub.with(satish(), c -> c.issueTime(java.util.Date.from(java.time.Instant.now().minusSeconds(900)))
                .expirationTime(java.util.Date.from(java.time.Instant.now().minusSeconds(300))));
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(expired))));
    }

    @Test
    void aTokenForAnotherAudienceIsRefused() throws Exception {
        for (List<String> aud : List.of(List.of("payments"), List.of("customer-bff", "payments-bff"), List.of("ledger-admin"))) {
            assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.audience(aud))))));
        }
    }

    @Test
    void aTokenWithABlankOrNoAudienceIsRefused() throws Exception {
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.audience(""))))));
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.audience(" "))))));
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.audience((String) null))))));
    }

    @Test
    void aTokenFromAnotherIssuerIsRefused() throws Exception {
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.issuer("http://evil.example/realms/horus-bank"))))));
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.issuer(null))))));
    }

    @Test
    void aTokenFromAClientNotAllowedHereIsRefused() throws Exception {
        for (String azp : List.of("customer-pwa", "payments-bff-svc", "payments-operator")) {
            assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.claim("azp", azp))))));
        }
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.claim("azp", null))))));
    }

    @Test
    void aForgedSignatureIsRefused() throws Exception {
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.forge(satish().build()))));
        assertGeneric401(getAccounts(IssuerStub.bearer(IDP.signWithUnknownKey(satish().build()))));
        // The signature of a good token over a changed payload: the tenant is swapped after signing.
        String[] parts = IDP.sign(satish().build()).split("\\.");
        String otherPayload = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                IssuerStub.with(satish(), c -> c.claim("tenant_id", "bank-b")).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertGeneric401(getAccounts("Bearer " + parts[0] + "." + otherPayload + "." + parts[2]));
    }

    @Test
    void anUnsignedTokenIsRefused() throws Exception {
        String unsigned = new com.nimbusds.jwt.PlainJWT(satish().build()).serialize();
        assertGeneric401(getAccounts(IssuerStub.bearer(unsigned)));
    }

    @Test
    void aTokenFromAnotherTenantDoesNotSeeTheFirstTenantsAccounts() throws Exception {
        var bankB = IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.claim("tenant_id", "bank-b"))));
        var list = getAccounts(bankB);
        assertThat(list.statusCode()).as(list.body()).isEqualTo(200);
        assertThat(json(list).path("data").size()).isZero();
        assertThat(list.body()).doesNotContain(SATISH_EVERYDAY);
        var balance = get("/api/v1/accounts/" + SATISH_EVERYDAY + "/balance", bankB);
        assertThat(balance.statusCode()).as(balance.body()).isEqualTo(404);
        assertThat(balance.body()).doesNotContain("amountMinor");
        var facts = IssuerStub.bearer(IDP.sign(IssuerStub.claims(AUDIENCE, "payment-process-svc", "bank-b", READ).build()));
        var factsRes = get("/api/v1/accounts/" + SATISH_EVERYDAY + "/facts", facts);
        assertThat(factsRes.statusCode()).as(factsRes.body()).isEqualTo(404);
    }

    @Test
    void aServiceTokenCannotNameTheFirstTenantInAHeader() throws Exception {
        var bankB = IssuerStub.bearer(IDP.sign(IssuerStub.claims(AUDIENCE, CLIENT, "bank-b", READ + " svc:on-behalf").build()));
        var req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/accounts")).GET().header("Authorization", bankB)
                .header("X-Tenant-Id", "bank-a").header("X-Customer-Id", "C-1001").build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(res.body()).isEqualTo(403);
        assertThat(json(res).path("code").asString()).isEqualTo("TENANT_FORBIDDEN");
        assertThat(res.body()).doesNotContain(SATISH_EVERYDAY);
    }

    @Test
    void aMissingOrWrongScopeIsForbidden() throws Exception {
        for (String scope : List.of("", "openid", "svc:payments.read", "accounts:read", "svc:ledger.reader")) {
            var res = getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.claim("scope", scope)))));
            assertThat(res.statusCode()).as(scope + ": " + res.body()).isEqualTo(403);
            assertThat(json(res).path("code").asString()).isEqualTo("FORBIDDEN");
            assertThat(json(res).path("detail").asString()).isEqualTo("The token does not allow this operation.");
            assertNoLeak(res);
        }
        var noScope = getAccounts(IssuerStub.bearer(IDP.sign(IssuerStub.with(satish(), c -> c.claim("scope", null)))));
        assertThat(noScope.statusCode()).as(noScope.body()).isEqualTo(403);
    }

    @Test
    void aKeySetOutageIsAServiceErrorWithRetryAfter() throws Exception {
        IDP.down = true;
        var res = getAccounts(IssuerStub.bearer(IDP.signWithUnknownKey(satish().build())));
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
            assertThatThrownBy(() -> new SpringApplicationBuilder(LedgerApplication.class).web(WebApplicationType.SERVLET)
                    .run("--server.port=0", "--horus.events.relay-enabled=false", "--spring.kafka.admin.fail-fast=false",
                            "--spring.datasource.url=" + POSTGRES.getJdbcUrl() + "&currentSchema=ledger",
                            "--spring.datasource.username=" + POSTGRES.getUsername(), "--spring.datasource.password=" + POSTGRES.getPassword(),
                            "--spring.flyway.locations=classpath:db/migration,classpath:db/seed",
                            "--horus.security.jwks-uri=" + IDP.jwksUri(), "--horus.security.audience=" + blank).close())
                    .rootCause().hasMessageContaining("OIDC_AUDIENCE");
        }
    }
}
