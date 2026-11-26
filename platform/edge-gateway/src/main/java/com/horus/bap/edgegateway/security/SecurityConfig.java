package com.horus.bap.edgegateway.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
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

    @Bean
    SecurityWebFilterChain edgeSecurity(ServerHttpSecurity http, @Value("${edge.session-cookie:hb_session}") String cookie) {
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
                .oauth2ResourceServer(o -> o.jwt(j -> { }))
                .build();
    }
}
