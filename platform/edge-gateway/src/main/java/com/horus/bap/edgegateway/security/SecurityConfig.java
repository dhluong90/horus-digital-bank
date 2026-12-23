package com.horus.bap.edgegateway.security;

import java.util.List;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.ServerAuthenticationEntryPointFailureHandler;
import org.springframework.security.web.server.authentication.ServerAuthenticationFailureHandler;
import reactor.core.publisher.Mono;

/**
 * The edge keeps unauthenticated traffic out of the BFFs (T-03).
 * <ul>
 *   <li>Open: health probes, the static PWA bundle and the sign-in call {@code POST /v1/sessions}.</li>
 *   <li>A request with {@code Authorization: Bearer} must carry a valid token (signature, expiry, issuer); an invalid one is 401.</li>
 *   <li>A request with the session cookie is passed on: the session lives in Redis, and each BFF loads it and validates the
 *       token inside it on every request. The edge does not read Redis.</li>
 *   <li>Anything else is 401.</li>
 * </ul>
 */
@Configuration
@EnableWebFluxSecurity
class SecurityConfig {

    /**
     * Signature, expiry, issuer, then the audience of the BFFs and the customer sign-in clients (azp). A service token
     * (client-credentials, audience of a downstream service) is refused at the edge (#48).
     */
    @Bean
    ReactiveJwtDecoder edgeJwtDecoder(@Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String jwkSetUri,
                                      @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
                                      @Value("${edge.audience:customer-bff}") String audience,
                                      @Value("${edge.allowed-clients:customer-pwa,customer-bff,customer-mobile}") List<String> clients) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(jwkSetUri).build();
        decoder.setJwtValidator(tokenValidator(issuer, audience, clients));
        return generic(decoder);
    }

    /** The only text a caller sees for a refused token; the real reason goes to the server log (#132). */
    static final String GENERIC_DESCRIPTION = "The token is not valid.";

    private static final Log LOG = LogFactory.getLog(SecurityConfig.class);

    // Same rules as com.horus.bap.commons.web.TokenValidators in common-web; the edge is reactive and does not use it. Change both together.
    static OAuth2TokenValidator<Jwt> tokenValidator(String issuer, String audience, List<String> clients) {
        if (audience == null || audience.isBlank()) {
            throw new IllegalStateException("The token audience is blank. Set edge.audience (OIDC_AUDIENCE); the gateway will not "
                    + "start with the check switched off.");
        }
        if (clients == null || clients.stream().allMatch(c -> c == null || c.isBlank())) {
            throw new IllegalStateException("The allowed client list is blank. Set edge.allowed-clients (OIDC_ALLOWED_CLIENTS); the "
                    + "gateway will not start with the check switched off.");
        }
        OAuth2TokenValidator<Jwt> aud = jwt -> jwt.getAudience() != null && jwt.getAudience().contains(audience)
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "The token is not meant for this service.", null));
        // A token without azp fails the check; it never throws, whatever list type the clients come in (#131).
        List<String> allowed = clients.stream().filter(c -> c != null && !c.isBlank()).toList();
        OAuth2TokenValidator<Jwt> azp = jwt -> {
            String party = jwt.getClaimAsString("azp");
            return party != null && allowed.contains(party) ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token",
                            party == null ? "The token names no calling client." : "The calling client is not allowed here.", null));
        };
        var all = new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer), aud, azp);
        return jwt -> {
            OAuth2TokenValidatorResult result = all.validate(jwt);
            if (result.hasErrors()) {
                LOG.warn("Token refused: " + logSafe(String.valueOf(result.getErrors())));
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", GENERIC_DESCRIPTION, null));
            }
            return result;
        };
    }

    /**
     * Decode failures (signature, format) keep their reason in the log and show the caller the generic text. A bad token stays a
     * {@link BadJwtException} (401); an outage of the key set stays an infrastructure failure, answered 503 by {@link #entryPoint()}.
     */
    static ReactiveJwtDecoder generic(ReactiveJwtDecoder inner) {
        return token -> inner.decode(token).onErrorMap(JwtException.class, e -> {
            if (e instanceof BadJwtException) {
                LOG.warn("Token refused: " + logSafe(e.getMessage()));
                return new BadJwtException(GENERIC_DESCRIPTION);
            }
            LOG.error("Token could not be checked: " + logSafe(e.getMessage()));
            return new JwtException("The token could not be checked.");
        });
    }

    /** 401 with a bare Bearer challenge for a bad token (no reason in the header); 503 when the identity provider is out. */
    static ServerAuthenticationEntryPoint entryPoint() {
        return (exchange, ex) -> {
            var response = exchange.getResponse();
            if (ex instanceof AuthenticationServiceException) {
                response.setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
                response.getHeaders().set("Retry-After", "5");
            } else {
                response.setStatusCode(HttpStatus.UNAUTHORIZED);
                response.getHeaders().set("WWW-Authenticate", "Bearer");
            }
            return response.setComplete();
        };
    }

    /**
     * Answers every bearer failure through {@link #entryPoint()}, an outage included. The default handler rethrows an
     * {@link AuthenticationServiceException}, which would escape the chain as a server error instead of a 503 (#131).
     */
    static ServerAuthenticationFailureHandler failureHandler() {
        var handler = new ServerAuthenticationEntryPointFailureHandler(entryPoint());
        handler.setRethrowAuthenticationServiceException(false);
        return handler;
    }

    /** Control characters of a caller-chosen value become spaces and the length is capped, so one refusal is one log line. */
    static String logSafe(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029]+", " ");
        return flat.length() > 300 ? flat.substring(0, 300) : flat;
    }

    @Bean
    SecurityWebFilterChain edgeSecurity(ServerHttpSecurity http, @Value("${edge.session-cookie:hb_session}") String cookie,
                                        ReactiveJwtDecoder edgeJwtDecoder) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable) // SameSite cookie plus JSON-only API; the BFF owns CSRF for cookie calls
                .authorizeExchange(x -> x
                        .pathMatchers("/actuator/health/**", "/", "/index.html", "/assets/**", "/icons/**", "/sw.js",
                                "/manifest.webmanifest", "/favicon.ico", "/app/**").permitAll()
                        .pathMatchers(HttpMethod.POST, "/v1/sessions").permitAll()
                        .anyExchange().access((auth, ctx) -> auth
                                .map(a -> new AuthorizationDecision(a instanceof JwtAuthenticationToken))
                                .defaultIfEmpty(new AuthorizationDecision(false))
                                .map(d -> d.isGranted() || ctx.getExchange().getRequest().getCookies().containsKey(cookie)
                                        ? new AuthorizationDecision(true) : d)))
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtDecoder(edgeJwtDecoder)).authenticationEntryPoint(entryPoint())
                        .authenticationFailureHandler(failureHandler()))
                .build();
    }
}
