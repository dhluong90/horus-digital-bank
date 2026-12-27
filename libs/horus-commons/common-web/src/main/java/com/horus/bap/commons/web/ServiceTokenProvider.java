package com.horus.bap.commons.web;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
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
    /** After a failure nobody asks the endpoint again for this long; whoever needs a new token gets the failure at once. */
    private static final Duration PAUSE_AFTER_FAILURE = Duration.ofSeconds(2);

    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private final String scope;
    private final RestClient client;
    private final Clock clock;
    /** Held by the one caller that asks the endpoint. */
    private final ReentrantLock asking = new ReentrantLock();
    private volatile Token held;
    private volatile Failure lastFailure;

    public ServiceTokenProvider(String tokenUri, String clientId, String clientSecret, RestClient.Builder builder, Clock clock) {
        this(tokenUri, clientId, clientSecret, null, builder, clock, ServiceTokenLimits.DEFAULT);
    }

    public ServiceTokenProvider(String tokenUri, String clientId, String clientSecret, RestClient.Builder builder, Clock clock,
                                ServiceTokenLimits limits) {
        this(tokenUri, clientId, clientSecret, null, builder, clock, limits);
    }

    public ServiceTokenProvider(String tokenUri, String clientId, String clientSecret, String scope, RestClient.Builder builder,
                                Clock clock) {
        this(tokenUri, clientId, clientSecret, scope, builder, clock, ServiceTokenLimits.DEFAULT);
    }

    /**
     * As above, but also asks the realm for these optional client scopes (space separated). Keycloak adds them to the
     * client's default scopes, so the token carries the defaults plus these. A service that uses one provider per downstream
     * keeps an optional scope (for example {@code svc:on-behalf}) off the tokens that did not ask for it; it does not remove
     * the default scopes, and their audiences, from any of them.
     */
    public ServiceTokenProvider(String tokenUri, String clientId, String clientSecret, String scope, RestClient.Builder builder,
                                Clock clock, ServiceTokenLimits limits) {
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.scope = scope;
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(limits.connectTimeout()).build());
        factory.setReadTimeout(limits.readTimeout());
        this.client = builder.requestFactory(factory).build();
        this.clock = clock;
    }

    /**
     * The bearer token, or empty when service sign-in is off. A new token is asked for shortly before the held one expires. While that
     * is under way or has just failed, the held token is used as long as it is valid. Without a valid one, callers wait together for one
     * attempt and all get its failure, so none waits longer than one attempt takes. A token endpoint that does not answer in time is a
     * {@link org.springframework.web.client.RestClientException}, like any other failed call.
     */
    public Optional<String> bearer() {
        if (tokenUri == null || tokenUri.isBlank()) {
            return Optional.empty();
        }
        Token current = held;
        if (current != null && !clock.instant().isAfter(current.expiresAt().minus(SKEW))) {
            return Optional.of(current.value());
        }
        if (isValid(current)) {
            if (pausing() || !asking.tryLock()) {
                return Optional.of(current.value());
            }
        } else {
            asking.lock();
        }
        try {
            return Optional.of(renew());
        } finally {
            asking.unlock();
        }
    }

    /** Only with the lock. Another caller may have got the token, or the failure, while this one waited. */
    private String renew() {
        Token current = held;
        if (current != null && !clock.instant().isAfter(current.expiresAt().minus(SKEW))) {
            return current.value();
        }
        RuntimeException failure;
        if (pausing()) {
            failure = lastFailure.cause();
        } else {
            try {
                Token fresh = ask();
                held = fresh;
                lastFailure = null;
                return fresh.value();
            } catch (RuntimeException e) {
                lastFailure = new Failure(e, clock.instant().plus(PAUSE_AFTER_FAILURE));
                failure = e;
            }
        }
        if (isValid(current)) {
            return current.value();
        }
        throw failure;
    }

    private boolean isValid(Token t) {
        return t != null && clock.instant().isBefore(t.expiresAt());
    }

    private boolean pausing() {
        Failure f = lastFailure;
        return f != null && clock.instant().isBefore(f.until());
    }

    private Token ask() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        if (scope != null && !scope.isBlank()) {
            form.add("scope", scope);
        }
        Instant askedAt = clock.instant();
        TokenResponse r = client.post().uri(tokenUri).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                .retrieve().body(TokenResponse.class);
        if (r == null || r.access_token() == null) {
            throw new IllegalStateException("token endpoint returned no token");
        }
        return new Token(r.access_token(), askedAt.plusSeconds(r.expires_in() > 0 ? r.expires_in() : 60));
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

    private record Token(String value, Instant expiresAt) {
    }

    private record Failure(RuntimeException cause, Instant until) {
    }

    record TokenResponse(String access_token, long expires_in) {
    }
}
