package com.horus.bap.edgegateway.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

class EdgeTokenValidatorTest {

    static final String ISSUER = "http://localhost:8180/realms/horus-bank";

    static Jwt token(String azp, List<String> aud) {
        return Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).subject("u").audience(aud).claim("azp", azp)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    }

    private boolean accepts(Jwt jwt) {
        return !SecurityConfig.tokenValidator(ISSUER, "customer-bff", List.of("customer-pwa", "customer-bff")).validate(jwt).hasErrors();
    }

    @Test
    void aCustomerTokenFromTheBffClientIsAccepted() {
        assertTrue(accepts(token("customer-bff", List.of("customer-bff", "payments-bff"))));
        assertTrue(accepts(token("customer-pwa", List.of("customer-bff", "payments-bff"))));
    }

    @Test
    void aServiceTokenIsRefusedAtTheEdge() {
        assertFalse(accepts(token("payments-bff-svc", List.of("payment-process"))));
    }

    @Test
    void aTokenOfAnotherClientIsRefusedEvenWithTheBffAudience() {
        assertFalse(accepts(token("payment-process-svc", List.of("customer-bff"))));
    }

    @Test
    void aBlankAudienceStopsTheStartNamingTheSetting() {
        var e = assertThrows(IllegalStateException.class, () -> SecurityConfig.tokenValidator(ISSUER, " ", List.of("customer-bff")));
        assertTrue(e.getMessage().contains("OIDC_AUDIENCE"), e.getMessage());
    }

    @Test
    void anEmptyClientListStopsTheStartNamingTheSetting() {
        var e = assertThrows(IllegalStateException.class, () -> SecurityConfig.tokenValidator(ISSUER, "customer-bff", List.of()));
        assertTrue(e.getMessage().contains("OIDC_ALLOWED_CLIENTS"), e.getMessage());
    }

    @Test
    void everyRefusalCarriesTheSameGenericText() {
        var validator = SecurityConfig.tokenValidator(ISSUER, "customer-bff", List.of("customer-pwa"));
        for (Jwt jwt : List.of(token("customer-pwa", List.of("iam")), token("other", List.of("customer-bff")))) {
            var errors = validator.validate(jwt).getErrors();
            assertEquals(1, errors.size());
            assertEquals(SecurityConfig.GENERIC_DESCRIPTION, errors.iterator().next().getDescription());
        }
    }

    @Test
    void aBadTokenStaysA401KindOfFailureAndAnOutageDoesNot() {
        var bad = SecurityConfig.generic(t -> reactor.core.publisher.Mono.error(new org.springframework.security.oauth2.jwt.BadJwtException("Signed JWT rejected: Invalid signature")));
        var outage = SecurityConfig.generic(t -> reactor.core.publisher.Mono.error(new org.springframework.security.oauth2.jwt.JwtException("Couldn't retrieve remote JWK set")));
        var b = assertThrows(org.springframework.security.oauth2.jwt.BadJwtException.class, () -> bad.decode("x").block());
        assertEquals(SecurityConfig.GENERIC_DESCRIPTION, b.getMessage());
        var o = assertThrows(org.springframework.security.oauth2.jwt.JwtException.class, () -> outage.decode("x").block());
        assertFalse(o instanceof org.springframework.security.oauth2.jwt.BadJwtException);
        assertFalse(o.getMessage().contains("JWK"));
    }

    @Test
    void anOutageAnswers503AndABadTokenAnswers401() {
        var entry = SecurityConfig.entryPoint();
        var out = org.springframework.mock.web.server.MockServerWebExchange.from(org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/v1/x"));
        entry.commence(out, new org.springframework.security.authentication.AuthenticationServiceException("JWK set unreachable")).block();
        assertEquals(503, out.getResponse().getStatusCode().value());
        var bad = org.springframework.mock.web.server.MockServerWebExchange.from(org.springframework.mock.http.server.reactive.MockServerHttpRequest.get("/v1/x"));
        entry.commence(bad, new org.springframework.security.oauth2.server.resource.InvalidBearerTokenException("Jwt expired at 2026-01-01")).block();
        assertEquals(401, bad.getResponse().getStatusCode().value());
        assertFalse(String.valueOf(bad.getResponse().getHeaders().getFirst("WWW-Authenticate")).contains("expired"));
    }

    @Test
    void aTokenWithNoAuthorizedPartyIsRefusedWithoutThrowing() {
        var validator = SecurityConfig.tokenValidator(ISSUER, "customer-bff", List.of("customer-pwa", "customer-bff"));
        var noAzp = Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).subject("u").audience(List.of("customer-bff"))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        var errors = validator.validate(noAzp).getErrors();
        assertEquals(1, errors.size());
        assertEquals(SecurityConfig.GENERIC_DESCRIPTION, errors.iterator().next().getDescription());
    }

    @Test
    void aKeySetOutageThroughTheFilterChainAnswers503WithRetryAfter() {
        org.springframework.security.oauth2.jwt.ReactiveJwtDecoder down = SecurityConfig.generic(
                t -> reactor.core.publisher.Mono.error(new org.springframework.security.oauth2.jwt.JwtException("Couldn't retrieve remote JWK set")));
        var chain = new SecurityConfig().edgeSecurity(org.springframework.security.config.web.server.ServerHttpSecurity.http(), "hb_session", down);
        var client = org.springframework.test.web.reactive.server.WebTestClient
                .bindToWebHandler(exchange -> exchange.getResponse().setComplete())
                .webFilter(new org.springframework.security.web.server.WebFilterChainProxy(chain)).build();
        client.get().uri("/v1/accounts").header("Authorization", "Bearer a.b.c").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "5");
        var bad = SecurityConfig.generic(t -> reactor.core.publisher.Mono.error(new org.springframework.security.oauth2.jwt.BadJwtException("Signed JWT rejected")));
        var badChain = new SecurityConfig().edgeSecurity(org.springframework.security.config.web.server.ServerHttpSecurity.http(), "hb_session", bad);
        org.springframework.test.web.reactive.server.WebTestClient.bindToWebHandler(exchange -> exchange.getResponse().setComplete())
                .webFilter(new org.springframework.security.web.server.WebFilterChainProxy(badChain)).build()
                .get().uri("/v1/accounts").header("Authorization", "Bearer a.b.c").exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void logTextHasNoControlCharacters() {
        assertEquals("a b", SecurityConfig.logSafe("a\nb"));
    }
}
