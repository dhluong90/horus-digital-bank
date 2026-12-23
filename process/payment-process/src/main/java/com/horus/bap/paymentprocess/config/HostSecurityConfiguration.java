package com.horus.bap.paymentprocess.config;

import io.github.dhluong90.bpm.host.security.BpmProblemAccessDeniedHandler;
import io.github.dhluong90.bpm.host.security.BpmProblemAuthenticationEntryPoint;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import java.util.function.Supplier;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.AbstractOAuth2TokenAuthenticationToken;
import org.springframework.security.oauth2.server.resource.authentication.BearerTokenAuthentication;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * The host's own security, in one chain, as the engines expect. Payment calls use bearer tokens from Keycloak; the
 * cockpit under {@code /bpm/cockpit} and the engine APIs under {@code /api/bpm/**} use a session sign-in. The tenant is the
 * {@code tenant_id} claim of the token. The engines add no authentication of their own.
 *
 * <p>Operator sign-in exists on the {@code dev} profile only: users {@code ops} (reads), {@code maker} (drafts a rule
 * change and asks to publish) and {@code checker} (approves it; nobody approves their own change), all with the password
 * from {@code HORUS_DEMO_PASSWORD}. A real host signs operators in through its identity provider.
 */
@Configuration(proxyBeanMethods = false)
class HostSecurityConfiguration {

    static final String DEV_PROFILE = "dev";
    /** The authority a payment-channel token gets: the engines map it to start a process and evaluate a rule set. */
    static final String CHANNEL_ROLE = "ROLE_PAYMENT_CHANNEL";
    static final String OPS_ROLE = "PAYMENT_OPS";
    /** Demo roles for changing a rule live: the maker drafts and asks to publish, a different checker approves. */
    static final String RULE_MAKER_ROLE = "PAYMENT_RULE_MAKER";
    static final String RULE_CHECKER_ROLE = "PAYMENT_RULE_CHECKER";

    private static final Log LOG = LogFactory.getLog(HostSecurityConfiguration.class);

    @Bean
    SecurityFilterChain hostSecurity(HttpSecurity http, ObjectProvider<JwtDecoder> jwtDecoder, Environment environment,
                                     BpmProblemAuthenticationEntryPoint problemEntryPoint,
                                     BpmProblemAccessDeniedHandler problemAccessDenied,
                                     tools.jackson.databind.ObjectMapper json) throws Exception {
        // A bad token keeps the engine's own problem body (401); an identity provider outage answers 503 (#132).
        var tokenEntryPoint = new com.horus.bap.commons.web.TokenAuthenticationEntryPoint(json, problemEntryPoint);
        boolean acceptsTokens = jwtDecoder.getIfAvailable() != null;
        if (!acceptsTokens) {
            throw new IllegalStateException("No JwtDecoder: set horus.security.jwks-uri (OIDC_JWKS_URI). The service fails closed.");
        }
        var api = PathPatternRequestMatcher.withDefaults().matcher("/api/bpm/**");
        var processApi = PathPatternRequestMatcher.withDefaults().matcher("/process/**");
        http.authorizeHttpRequests(requests -> requests
                        // The error dispatch keeps the status the request already has; refusing it would turn any failure into 401 (#131).
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // The engine routes take the operator's session only. A bearer token, including the one the payments BFF exchanged
                        // for a customer's (#455), never starts or reads an engine process directly: it reaches the engine only through
                        // /process/**, which binds the customer to the token claims and marks the jti used (ADR-0011).
                        .requestMatchers("/api/bpm/**", "/bpm/**").access(HostSecurityConfiguration::sessionOnly)
                        .anyRequest().authenticated())
                .formLogin(Customizer.withDefaults())
                .logout(Customizer.withDefaults())
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfCookies(environment))
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .ignoringRequestMatchers(HostSecurityConfiguration::bearerRequest))
                .exceptionHandling(e -> e
                        .defaultAuthenticationEntryPointFor(tokenEntryPoint, api)
                        .defaultAuthenticationEntryPointFor(tokenEntryPoint, processApi)
                        .defaultAccessDeniedHandlerFor(problemAccessDenied, api)
                        .defaultAccessDeniedHandlerFor(problemAccessDenied, processApi))
                // The bearer filter answers an outage through the entry point (503) instead of rethrowing it to the container (#131).
                .oauth2ResourceServer(server -> server.jwt(jwt -> jwt.jwtAuthenticationConverter(scopesAndChannelRole()))
                        .withObjectPostProcessor(tokenEntryPoint.onBearerFilter())
                        .authenticationEntryPoint(tokenEntryPoint));
        return http.build();
    }

    /** Granted to a signed-in operator session; refused for a bearer token whatever its scopes, audience or {@code azp}. */
    static AuthorizationDecision sessionOnly(Supplier<? extends Authentication> authentication, RequestAuthorizationContext context) {
        Authentication current = authentication.get();
        boolean operator = current != null && current.isAuthenticated() && !(current instanceof AnonymousAuthenticationToken)
                && !(current instanceof BearerTokenAuthentication || current instanceof AbstractOAuth2TokenAuthenticationToken<?>);
        return new AuthorizationDecision(operator);
    }

    static CookieCsrfTokenRepository csrfCookies(Environment environment) {
        boolean secure = environment.getProperty("server.servlet.session.cookie.secure", Boolean.class, true);
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieCustomizer(cookie -> cookie.secure(secure).sameSite("Lax"));
        return repository;
    }

    /** A bearer request carries no cookie, so a forged cross-site request cannot use it. */
    static boolean bearerRequest(HttpServletRequest request) {
        String authorization = request.getHeader("Authorization");
        return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7);
    }

    /** The operator for the cockpit, on the dev profile only. Elsewhere the store is empty and nobody signs in with the form. */
    @Bean
    InMemoryUserDetailsManager hostUsers(Environment environment, @Value("${HORUS_DEMO_PASSWORD:}") String password) {
        List<UserDetails> users = new ArrayList<>();
        if (environment.matchesProfiles(DEV_PROFILE)) {
            if (password.isBlank()) {
                LOG.warn("HORUS_DEMO_PASSWORD is not set, so the demo operator cannot sign in to the cockpit.");
            } else {
                var encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
                users.add(User.withUsername("ops").password(encoder.encode(password)).roles(OPS_ROLE).build());
                users.add(User.withUsername("maker").password(encoder.encode(password)).roles(RULE_MAKER_ROLE).build());
                users.add(User.withUsername("checker").password(encoder.encode(password)).roles(RULE_CHECKER_ROLE).build());
            }
        }
        return new InMemoryUserDetailsManager(users);
    }

    /**
     * Scope claims become {@code SCOPE_*} authorities for the endpoint checks. A token that may start payments (svc:payment.start)
     * and names a customer, which is the token the BFF exchanged for the customer's (#455), also gets the channel role, which
     * {@code application.yml} maps to engine permissions. A service token that asked for the optional scope has no customer and gets no role.
     */
    static JwtAuthenticationConverter scopesAndChannelRole() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
            String customer = jwt.getClaimAsString("customer_id");
            if (customer != null && !customer.isBlank()
                    && authorities.stream().anyMatch(a -> a.getAuthority().equals("SCOPE_svc:payment.start"))) {
                authorities.add(new SimpleGrantedAuthority(CHANNEL_ROLE));
            }
            return authorities;
        });
        return converter;
    }
}
