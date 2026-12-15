package com.horus.bap.paymentsbff.adapter.out.keycloak;

import com.horus.bap.paymentsbff.application.port.out.TokenExchange;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.http.MediaType;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Keycloak standard token exchange (RFC 8693). The subject and the issued token are never logged; only Keycloak's error code is. */
public class KeycloakTokenExchange implements TokenExchange {

    private static final Log LOG = LogFactory.getLog(KeycloakTokenExchange.class);
    private static final String ACCESS_TOKEN = "urn:ietf:params:oauth:token-type:access_token";

    private final RestClient client;
    private final ObjectMapper json;
    private final String tokenUri;
    private final String clientId;
    private final String clientSecret;
    private final String audience;
    private final String scope;

    public KeycloakTokenExchange(RestClient client, ObjectMapper json, String tokenUri, String clientId, String clientSecret, String audience,
                                 String scope) {
        this.client = client;
        this.json = json;
        this.tokenUri = tokenUri;
        this.clientId = clientId;
        this.clientSecret = clientSecret;
        this.audience = audience;
        this.scope = scope;
    }

    record Issued(String access_token) {
    }

    @Override
    public String exchange(String customerAccessToken) {
        return exchange(customerAccessToken, scope);
    }

    @Override
    public String exchange(String customerAccessToken, String scope) {
        if (tokenUri == null || tokenUri.isBlank() || customerAccessToken == null || customerAccessToken.isBlank()) {
            throw new Refused("not_configured");
        }
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);
        form.add("subject_token", customerAccessToken);
        form.add("subject_token_type", ACCESS_TOKEN);
        form.add("requested_token_type", ACCESS_TOKEN);
        form.add("audience", audience);
        form.add("scope", scope);
        try {
            Issued issued = client.post().uri(tokenUri).contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form).retrieve().body(Issued.class);
            if (issued == null || issued.access_token() == null || issued.access_token().isBlank()) {
                throw new Refused("no_token");
            }
            return issued.access_token();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().is5xxServerError()) {
                LOG.warn("token exchange: identity provider answered " + e.getStatusCode().value());
                throw new Unavailable("identity provider answered " + e.getStatusCode().value(), e);
            }
            String code = errorCode(e);
            LOG.warn("token exchange refused: " + code);
            throw new Refused(code);
        } catch (ResourceAccessException e) {
            LOG.warn("token exchange: identity provider unreachable or slow");
            throw new Unavailable("identity provider unreachable", e);
        }
    }

    private String errorCode(RestClientResponseException e) {
        try {
            Object code = json.readValue(e.getResponseBodyAsByteArray(), java.util.Map.class).get("error");
            return code == null ? "unknown" : String.valueOf(code).replaceAll("[^A-Za-z_]", "");
        } catch (RuntimeException ignored) {
            return "unknown";
        }
    }
}
