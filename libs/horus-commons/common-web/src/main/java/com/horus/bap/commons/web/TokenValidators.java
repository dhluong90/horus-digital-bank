package com.horus.bap.commons.web;

import java.util.List;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;

/** Token checks beyond signature and expiry: issuer, audience and authorised party (#48). */
public final class TokenValidators {

    public static final String AUTHORIZED_PARTY = "azp";

    private TokenValidators() {
    }

    /** Default checks plus the issuer when set, the audience when set and the {@code azp} allow-list when not empty. */
    public static OAuth2TokenValidator<Jwt> of(String issuer, String audience, List<String> allowedClients) {
        var validators = new java.util.ArrayList<OAuth2TokenValidator<Jwt>>();
        validators.add(issuer == null || issuer.isBlank() ? JwtValidators.createDefault() : JwtValidators.createDefaultWithIssuer(issuer));
        if (audience != null && !audience.isBlank()) {
            validators.add(audience(audience));
        }
        if (allowedClients != null && !allowedClients.isEmpty()) {
            validators.add(authorizedParty(allowedClients));
        }
        return new DelegatingOAuth2TokenValidator<>(validators);
    }

    static OAuth2TokenValidator<Jwt> audience(String required) {
        return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(required) ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "The token is not meant for this service.", null));
    }

    static OAuth2TokenValidator<Jwt> authorizedParty(List<String> allowed) {
        List<String> clients = List.copyOf(allowed);
        return jwt -> clients.contains(jwt.getClaimAsString(AUTHORIZED_PARTY)) ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "The calling client is not allowed here.", null));
    }
}
