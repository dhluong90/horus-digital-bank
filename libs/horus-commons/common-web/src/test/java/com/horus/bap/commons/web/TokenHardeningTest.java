package com.horus.bap.commons.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/** #130 and #132: a blank audience or client list stops the start, and a bad token gets one generic text. */
class TokenHardeningTest {

    static final String ISSUER = "http://localhost:8180/realms/horus-bank";

    static Jwt token(String azp, List<String> aud) {
        return Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).subject("u").audience(aud).claim("azp", azp)
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
    }

    @Test
    void blankAudienceFailsAtStartNamingTheSetting() {
        for (String blank : new String[] {null, "", "  "}) {
            var e = assertThrows(IllegalStateException.class, () -> TokenValidators.of(ISSUER, blank, List.of("payments-svc")));
            assertTrue(e.getMessage().contains("OIDC_AUDIENCE"), e.getMessage());
        }
    }

    @Test
    void emptyAllowedClientsFailsAtStartNamingTheSetting() {
        for (List<String> empty : new List[] {null, List.of(), List.of(" ")}) {
            var e = assertThrows(IllegalStateException.class, () -> TokenValidators.of(ISSUER, "ledger", empty));
            assertTrue(e.getMessage().contains("OIDC_ALLOWED_CLIENTS"), e.getMessage());
        }
    }

    @Test
    void bothSetStillWorks() {
        var validator = TokenValidators.of(ISSUER, "ledger", List.of("payment-process-svc"));
        assertFalse(validator.validate(token("payment-process-svc", List.of("ledger"))).hasErrors());
    }

    @Test
    void settingsCheckRefusesBlankValuesOnTheProperties() {
        var blankAud = new HorusSecurityProperties(true, "http://k/certs", ISSUER, "", List.of("a"));
        var noClients = new HorusSecurityProperties(true, "http://k/certs", ISSUER, "ledger", List.of());
        assertTrue(assertThrows(IllegalStateException.class, () -> TokenValidators.requireConfigured(blankAud)).getMessage()
                .contains("OIDC_AUDIENCE"));
        assertTrue(assertThrows(IllegalStateException.class, () -> TokenValidators.requireConfigured(noClients)).getMessage()
                .contains("OIDC_ALLOWED_CLIENTS"));
    }

    @Test
    void everyValidationFailureCarriesTheSameGenericText() {
        var validator = TokenValidators.of(ISSUER, "ledger", List.of("payment-process-svc"));
        var wrongAudience = validator.validate(token("payment-process-svc", List.of("iam")));
        var wrongClient = validator.validate(token("other-svc", List.of("ledger")));
        var expired = validator.validate(Jwt.withTokenValue("t").header("alg", "RS256").issuer(ISSUER).audience(List.of("ledger"))
                .claim("azp", "payment-process-svc").issuedAt(Instant.now().minusSeconds(900)).expiresAt(Instant.now().minusSeconds(600)).build());
        var wrongIssuer = validator.validate(Jwt.withTokenValue("t").header("alg", "RS256").issuer("http://evil").audience(List.of("ledger"))
                .claim("azp", "payment-process-svc").issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build());
        for (OAuth2TokenValidatorResult r : List.of(wrongAudience, wrongClient, expired, wrongIssuer)) {
            assertTrue(r.hasErrors());
            assertEquals(1, r.getErrors().size());
            var error = r.getErrors().iterator().next();
            assertEquals("invalid_token", error.getErrorCode());
            assertEquals(TokenValidators.GENERIC_DESCRIPTION, error.getDescription());
        }
    }

    @Test
    void decoderFailuresAreRewrittenToTheGenericText() {
        JwtDecoder failing = t -> {
            throw new BadJwtException("An error occurred while attempting to decode the Jwt: Signed JWT rejected: Invalid signature");
        };
        var e = assertThrows(BadJwtException.class, () -> new GenericErrorJwtDecoder(failing).decode("x"));
        assertEquals(TokenValidators.GENERIC_DESCRIPTION, e.getMessage());
    }

    // Follow-up: a key-set outage is not a bad token.
    @Test
    void anIdentityProviderOutageStaysAnInfrastructureFailure() {
        JwtDecoder down = t -> {
            throw new JwtException("An error occurred while attempting to decode the Jwt: Couldn't retrieve remote JWK set: Connection refused");
        };
        var e = assertThrows(JwtException.class, () -> new GenericErrorJwtDecoder(down).decode("x"));
        assertFalse(e instanceof BadJwtException);
        assertFalse(e.getMessage().contains("JWK"));
    }

    // Follow-up: the log line carries no control characters from a caller-chosen claim.
    @Test
    void logTextIsStrippedOfControlCharactersAndCapped() {
        assertEquals("a b c", LogSafe.clean("a\nb\r\tc"));
        assertTrue(LogSafe.clean("x".repeat(1000)).length() <= 300);
        assertEquals("", LogSafe.clean(null));
    }

    @Test
    void aTokenWithNoAuthorizedPartyIsRefusedWithTheGenericTextAndDoesNotThrow() {
        var noAzp = Jwt.withTokenValue("t").header("alg", "RS256").subject("service-account-x").audience(List.of("ledger"))
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60)).build();
        OAuth2TokenValidatorResult direct = TokenValidators.authorizedParty(List.of("customer-bff-svc")).validate(noAzp);
        assertTrue(direct.hasErrors());
        OAuth2TokenValidatorResult result = TokenValidators.of(null, "ledger", List.of("customer-bff-svc")).validate(noAzp);
        assertEquals(1, result.getErrors().size());
        assertEquals(TokenValidators.GENERIC_DESCRIPTION, result.getErrors().iterator().next().getDescription());
    }
}
