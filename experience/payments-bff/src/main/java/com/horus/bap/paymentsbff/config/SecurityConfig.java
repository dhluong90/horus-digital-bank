package com.horus.bap.paymentsbff.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Validates the bearer token again behind the edge (T-03): signature, expiry and issuer. Health probes and the
 * static PWA bundle are open, and so is the sign-in call.
 * The session cookie (hb_session) is turned into the bearer token stored in the Redis session by the session filter
 * that customer-bff and payments-bff add; until it lands only a bearer token passes. Add scope checks per operation with hasAuthority("SCOPE_<scope>") as contracts land.
 * The tenant comes from the validated token claim tenant_id and from nowhere else (T-04).
 */
@Configuration
class SecurityConfig {

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable) // bearer tokens in a header; revisit when the session cookie is added
                .authorizeHttpRequests(x -> x
                        .requestMatchers("/actuator/health/**", "/", "/index.html", "/assets/**", "/icons/**", "/sw.js",
                                "/manifest.webmanifest", "/favicon.ico", "/app/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/v1/sessions").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()))
                .build();
    }
}
