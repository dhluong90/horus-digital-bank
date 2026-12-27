package com.horus.bap.commons.web;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/**
 * Gets a client-credentials token for service-to-service calls and keeps it until shortly before it expires. A service
 * calls downstream with this token and never with the token of the customer (#48). With a blank token URI service sign-in
 * is off, for tests and for a mesh that authenticates calls itself.
 */
public class ServiceTokenProvider {

    /** The customer a service acts for. Honoured downstream only for a service token that holds {@code svc:on-behalf}. */
    public static final String CUSTOMER_HEADER = "X-Customer-Id";
    public static final String TENANT_HEADER = "X-Tenant-Id";

    private static final Duration SKEW = Duration.ofSeconds(20);
    /** Short, because {@link #bearer()} is synchronized: while one caller waits for the token endpoint, the others wait for it. */
    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(1);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(2);

    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private final String scope;
    private final RestClient client;
    private final Clock clock;
    private String token;
    private Instant expiresAt = Instant.MIN;

    public ServiceTokenProvider(String tokenUri, String clientId, String clientSecret, RestClient.Builder builder, Clock clock) {
        this(tokenUri, clientId, clientSecret, null, builder, clock);
    }

    /**
     * As above, but also asks the realm for these optional client scopes (space separated). Keycloak adds them to the
     * client's default scopes, so the token carries the defaults plus these. A service that uses one provider per downstream
     * keeps an optional scope (for example {@code svc:on-behalf}) off the tokens that did not ask for it; it does not remove
     * the default scopes, and their audiences, from any of them.
     */
    public ServiceTokenProvider(String tokenUri, String clientId, String clientSecret, String scope, RestClient.Builder builder,
                                Clock clock) {
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.scope = scope;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build());
        factory.setReadTimeout(READ_TIMEOUT);
        this.client = builder.requestFactory(factory).build();
        this.clock = clock;
    }

    /**
     * The bearer token, or empty when service sign-in is off. A token endpoint that does not answer in time is a
     * {@link org.springframework.web.client.RestClientException}, like any other failed call.
     */
    public synchronized Optional<String> bearer() {
        if (tokenUri == null || tokenUri.isBlank()) {
            return Optional.empty();
        }
        if (token == null || clock.instant().isAfter(expiresAt.minus(SKEW))) {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", clientId);
            form.add("client_secret", clientSecret);
            if (scope != null && !scope.isBlank()) {
                form.add("scope", scope);
            }
            TokenResponse r = client.post().uri(tokenUri).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(TokenResponse.class);
            if (r == null || r.access_token() == null) {
                throw new IllegalStateException("token endpoint returned no token");
            }
            token = r.access_token();
            expiresAt = clock.instant().plusSeconds(r.expires_in() > 0 ? r.expires_in() : 60);
        }
        return Optional.of(token);
    }

    /** Sets the service token and, when given, the customer the call is made for. */
    public void apply(HttpHeaders headers, String tenantId, String customerId) {
        bearer().ifPresent(headers::setBearerAuth);
        if (customerId != null) {
            headers.set(CUSTOMER_HEADER, customerId);
        }
        if (tenantId != null) {
            headers.set(TENANT_HEADER, tenantId);
        }
    }

    record TokenResponse(String access_token, long expires_in) {
    }
}
