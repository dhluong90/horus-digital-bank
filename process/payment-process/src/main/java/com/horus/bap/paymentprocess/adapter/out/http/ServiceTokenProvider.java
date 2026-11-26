package com.horus.bap.paymentprocess.adapter.out.http;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

/** Gets a client-credentials token for service-to-service calls and keeps it until shortly before it expires. */
public class ServiceTokenProvider {

    private static final Duration SKEW = Duration.ofSeconds(20);

    private final DownstreamProperties props;
    private final RestClient client;
    private final Clock clock;
    private String token;
    private Instant expiresAt = Instant.MIN;

    public ServiceTokenProvider(DownstreamProperties props, RestClient.Builder builder, Clock clock) {
        this.props = props;
        this.client = builder.build();
        this.clock = clock;
    }

    /** The bearer token, or empty when service sign-in is off. */
    public synchronized Optional<String> bearer() {
        if (props.tokenUri() == null || props.tokenUri().isBlank()) {
            return Optional.empty();
        }
        if (token == null || clock.instant().isAfter(expiresAt.minus(SKEW))) {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("grant_type", "client_credentials");
            form.add("client_id", props.clientId());
            form.add("client_secret", props.clientSecret());
            TokenResponse r = client.post().uri(props.tokenUri()).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form)
                    .retrieve().body(TokenResponse.class);
            if (r == null || r.access_token() == null) {
                throw new IllegalStateException("token endpoint returned no token");
            }
            token = r.access_token();
            expiresAt = clock.instant().plusSeconds(r.expires_in() > 0 ? r.expires_in() : 60);
        }
        return Optional.of(token);
    }

    record TokenResponse(String access_token, long expires_in) {
    }
}
