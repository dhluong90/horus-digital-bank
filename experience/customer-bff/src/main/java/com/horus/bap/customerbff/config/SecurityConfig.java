package com.horus.bap.customerbff.config;

import com.horus.bap.commons.session.SessionProperties;
import com.horus.bap.commons.session.SessionRefresher;
import com.horus.bap.commons.session.SessionStore;
import com.horus.bap.commons.session.SessionTokenFilter;
import com.horus.bap.commons.web.ProblemBody;
import com.horus.bap.commons.web.TokenAuthenticationEntryPoint;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.ObjectMapper;

/**
 * Validates the token again behind the edge (T-03): signature, expiry and issuer. A request with the session cookie is
 * turned into the bearer token held in the Redis session before that check, so a cookie is never trusted by itself.
 * Health probes, the static PWA bundle and the sign-in call are open. The tenant comes from the token claim and from nowhere else.
 * The cookie is SameSite=Lax and every state-changing call takes a JSON body, so a form posted from another site carries no session.
 */
@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http, SessionStore sessions, SessionProperties props, SessionRefresher refresher,
                                 ObjectMapper json) throws Exception {
        // 401 with the sign-in text for a bad token; 503 with Retry-After when the identity provider cannot be reached (#131).
        var tokens = new TokenAuthenticationEntryPoint(json, (req, res, ex) -> write(json, res, 401, "UNAUTHENTICATED", "Unauthorised",
                "Sign in to continue.", req.getRequestURI()));
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new SessionTokenFilter(sessions, props, refresher, props.refreshMargin(), java.time.Clock.systemUTC()), BearerTokenAuthenticationFilter.class)
                .authorizeHttpRequests(x -> x
                        // The error dispatch keeps the status the request already has; refusing it would turn any failure into 401 (#131).
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info", "/", "/index.html", "/assets/**", "/icons/**", "/sw.js",
                                "/manifest.webmanifest", "/favicon.ico", "/app/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/v1/sessions").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults())
                        .withObjectPostProcessor(tokens.onBearerFilter())
                        .authenticationEntryPoint(tokens)
                        .accessDeniedHandler((req, res, ex) -> write(json, res, 403, "FORBIDDEN", "Forbidden",
                                "The token does not allow this operation.", req.getRequestURI())))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(tokens)
                        .accessDeniedHandler((req, res, ex) -> write(json, res, 403, "FORBIDDEN", "Forbidden",
                                "The token does not allow this operation.", req.getRequestURI())))
                .build();
    }

    private static void write(ObjectMapper json, HttpServletResponse res, int status, String code, String title, String detail,
                              String instance) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getOutputStream().write(json.writeValueAsBytes(ProblemBody.of(status, code, title, detail, instance, null)));
    }
}
