package com.horus.bap.customerbff.adapter.out.identity;

import com.horus.bap.customerbff.application.port.out.IdentityProvider;
import com.horus.bap.customerbff.domain.model.SignedInCustomer;
import java.time.Clock;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Password grant against the confidential client customer-bff (POC sign-in; the passkey flow replaces it in the MVP). The
 * username and password go to Keycloak and are never stored. The access token is validated here with the same decoder
 * that protects every request, and the tenant and customer are read from its claims.
 */
public class KeycloakIdentityProvider implements IdentityProvider {

    private final RestClient client;
    private final JwtDecoder decoder;
    private final KeycloakProperties props;
    private final Clock clock;

    public KeycloakIdentityProvider(RestClient client, JwtDecoder decoder, KeycloakProperties props, Clock clock) {
        this.client = client;
        this.decoder = decoder;
        this.props = props;
        this.clock = clock;
    }

    record TokenResponse(String access_token, String refresh_token, long expires_in) {
    }

    @Override
    public Tokens authenticate(String username, String password) {
        MultiValueMap<String, String> form = form("password");
        form.add("username", username);
        form.add("password", password);
        form.add("scope", "openid");
        return exchange(form, username);
    }

    @Override
    public Tokens refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw new InvalidCredentialsException();
        }
        MultiValueMap<String, String> form = form("refresh_token");
        form.add("refresh_token", refreshToken);
        return exchange(form, "customer");
    }

    private MultiValueMap<String, String> form(String grantType) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", grantType);
        form.add("client_id", props.clientId());
        form.add("client_secret", props.clientSecret());
        return form;
    }

    private Tokens exchange(MultiValueMap<String, String> form, String nameFallback) {
        TokenResponse r;
        try {
            r = client.post().uri(props.tokenUri()).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve()
                    .body(TokenResponse.class);
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is4xxClientError()) {
                throw new InvalidCredentialsException();
            }
            throw e;
        }
        if (r == null || r.access_token() == null) {
            throw new IllegalStateException("The identity provider returned no token.");
        }
        Jwt jwt = decoder.decode(r.access_token());
        String tenant = jwt.getClaimAsString("tenant_id");
        String customer = jwt.getClaimAsString("customer_id");
        if (tenant == null || customer == null) {
            throw new InvalidCredentialsException();
        }
        return new Tokens(r.access_token(), r.refresh_token(), Instant.now(clock).plusSeconds(r.expires_in()),
                new SignedInCustomer(tenant, customer, displayName(jwt, nameFallback)));
    }

    private static String displayName(Jwt jwt, String fallback) {
        String name = jwt.getClaimAsString("name");
        if (name != null && !name.isBlank()) {
            return name;
        }
        String given = jwt.getClaimAsString("given_name");
        String family = jwt.getClaimAsString("family_name");
        String joined = ((given == null ? "" : given) + " " + (family == null ? "" : family)).trim();
        return joined.isEmpty() ? fallback : joined;
    }
}
