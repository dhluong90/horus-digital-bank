package com.horus.bap.commons.web;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;

/**
 * Token checks beyond signature and expiry: issuer, audience and authorised party (#48). The audience and the client
 * allow-list are required (#130): a blank value stops the start instead of switching a check off. Whatever check fails,
 * the caller gets one generic error and the real reason goes to the server log only (#132).
 *
 * <p>The edge gateway repeats these rules in {@code com.horus.bap.edgegateway.security.SecurityConfig} because it is reactive and
 * does not use common-web. Change both together.
 */
public final class TokenValidators {

    public static final String AUTHORIZED_PARTY = "azp";
    /** The only text a caller sees for a refused token. */
    public static final String GENERIC_DESCRIPTION = "The token is not valid.";

    private static final Log LOG = LogFactory.getLog(TokenValidators.class);

    private TokenValidators() {
    }

    /** Fails with a message naming the setting when the audience or the client allow-list is blank or missing. */
    public static void requireConfigured(String audience, List<String> allowedClients) {
        if (audience == null || audience.isBlank()) {
            throw new IllegalStateException("The token audience is blank. Set horus.security.audience (OIDC_AUDIENCE) to the audience "
                    + "this service requires; the service will not start with the check switched off.");
        }
        if (allowedClients == null || allowedClients.stream().allMatch(c -> c == null || c.isBlank())) {
            throw new IllegalStateException("The allowed client list is blank. Set horus.security.allowed-clients (OIDC_ALLOWED_CLIENTS) "
                    + "to the client ids that may call this service; the service will not start with the check switched off.");
        }
    }

    public static void requireConfigured(HorusSecurityProperties props) {
        requireConfigured(props.audience(), props.allowedClients());
    }

    /** Default checks plus the issuer when set, the required audience and the required {@code azp} allow-list. */
    public static OAuth2TokenValidator<Jwt> of(String issuer, String audience, List<String> allowedClients) {
        requireConfigured(audience, allowedClients);
        var validators = new ArrayList<OAuth2TokenValidator<Jwt>>();
        validators.add(issuer == null || issuer.isBlank() ? JwtValidators.createDefault() : JwtValidators.createDefaultWithIssuer(issuer));
        validators.add(audience(audience));
        validators.add(authorizedParty(allowedClients));
        return generic(new DelegatingOAuth2TokenValidator<>(validators));
    }

    /** Wraps a validator so that any failure becomes one generic error; the real reasons are logged. */
    public static OAuth2TokenValidator<Jwt> generic(OAuth2TokenValidator<Jwt> inner) {
        return jwt -> {
            OAuth2TokenValidatorResult result = inner.validate(jwt);
            if (!result.hasErrors()) {
                return result;
            }
            LOG.warn("Token refused: " + result.getErrors().stream()
                    .map(e -> LogSafe.clean(e.getErrorCode() + (e.getDescription() == null ? "" : " (" + e.getDescription() + ")")))
                    .collect(Collectors.joining("; ")));
            return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", GENERIC_DESCRIPTION, null));
        };
    }

    static OAuth2TokenValidator<Jwt> audience(String required) {
        return jwt -> jwt.getAudience() != null && jwt.getAudience().contains(required) ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "The token is not meant for this service.", null));
    }

    /** A token without {@code azp}, or with a client not on the list, fails the check; it never throws (#131). */
    static OAuth2TokenValidator<Jwt> authorizedParty(List<String> allowed) {
        List<String> clients = allowed.stream().filter(c -> c != null && !c.isBlank()).toList();
        return jwt -> {
            String azp = jwt.getClaimAsString(AUTHORIZED_PARTY);
            return azp != null && clients.contains(azp) ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                            azp == null ? "The token names no calling client." : "The calling client is not allowed here.", null));
        };
    }
}
