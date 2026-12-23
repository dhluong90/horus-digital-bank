package com.horus.bap.commons.web;

import jakarta.servlet.DispatcherType;
import java.io.IOException;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

/** Correlation filter, problem advice and the OIDC resource server with problem+json 401 and 403. */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(HorusSecurityProperties.class)
@EnableMethodSecurity
public class HorusWebAutoConfiguration {

    @Bean
    ProblemAdvice problemAdvice() {
        return new ProblemAdvice();
    }

    @Bean
    FilterRegistrationBean<CorrelationFilter> correlationFilter() {
        FilterRegistrationBean<CorrelationFilter> bean = new FilterRegistrationBean<>(new CorrelationFilter());
        bean.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return bean;
    }

    @Bean
    @ConditionalOnMissingBean(JwtDecoder.class)
    @ConditionalOnProperty(prefix = "horus.security", name = "jwks-uri")
    JwtDecoder horusJwtDecoder(HorusSecurityProperties props) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(props.jwksUri()).build();
        decoder.setJwtValidator(TokenValidators.of(props.issuer(), props.audience(), props.allowedClients()));
        return new GenericErrorJwtDecoder(decoder);
    }

    /** With the resource server on, a blank audience or client list stops the start, whichever decoder is in use (#130). */
    @Bean
    @ConditionalOnProperty(prefix = "horus.security", name = "enabled", havingValue = "true", matchIfMissing = true)
    InitializingBean horusTokenSettingsGuard(HorusSecurityProperties props) {
        return () -> TokenValidators.requireConfigured(props);
    }

    @Bean
    @ConditionalOnMissingBean(SecurityFilterChain.class)
    @ConditionalOnProperty(prefix = "horus.security", name = "enabled", havingValue = "true", matchIfMissing = true)
    SecurityFilterChain horusSecurityChain(HttpSecurity http, ObjectProvider<JwtDecoder> decoder, tools.jackson.databind.ObjectMapper json)
            throws Exception {
        if (decoder.getIfAvailable() == null) {
            throw new IllegalStateException("horus.security is enabled but no JwtDecoder exists. Set horus.security.jwks-uri "
                    + "(OIDC_JWKS_URI) or provide a JwtDecoder bean. The service fails closed.");
        }
        var entryPoint = new TokenAuthenticationEntryPoint(json);
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // The error dispatch keeps the status the request already has; refusing it would turn any failure into 401 (#131).
                .authorizeHttpRequests(a -> a.dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults())
                        .withObjectPostProcessor(entryPoint.onBearerFilter())
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler((req, res, ex) -> write(json, res, 403, "FORBIDDEN", "Forbidden",
                                "The token does not allow this operation.", req.getRequestURI())))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler((req, res, ex) -> write(json, res, 403, "FORBIDDEN", "Forbidden",
                                "The token does not allow this operation.", req.getRequestURI())));
        return http.build();
    }

    private static void write(tools.jackson.databind.ObjectMapper json, jakarta.servlet.http.HttpServletResponse res, int status,
                              String code, String title, String detail, String instance) throws IOException {
        res.setStatus(status);
        res.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        res.getOutputStream().write(json.writeValueAsBytes(ProblemBody.of(status, code, title, detail, instance, null)));
    }
}
