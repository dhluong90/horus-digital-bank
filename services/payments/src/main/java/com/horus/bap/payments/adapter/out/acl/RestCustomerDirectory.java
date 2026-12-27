package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CustomerDirectory;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/**
 * The customer service over HTTP ({@code services/customer/api/openapi.yaml}), called with the {@code payments-svc} token for
 * the customer named in {@code X-Customer-Id}. Fails closed: anything but a 200 answer is {@link Unavailable}. The mobile number
 * or NRIC goes in the body only and is never logged.
 */
public class RestCustomerDirectory implements CustomerDirectory {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestCustomerDirectory(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                                 ServiceTokenProvider tokens) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
    }

    @Override
    public boolean ownsProxy(String tenantId, String partyId, String proxyType, String proxyValue) {
        try {
            JsonNode r = client.post().uri("/api/v1/parties/{p}/proxy-ownership-checks", partyId)
                    .headers(h -> tokens.apply(h, tenantId, partyId)).contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("proxyType", proxyType, "proxyValue", proxyValue)).retrieve().body(JsonNode.class);
            if (r == null || !r.hasNonNull("owned")) {
                throw new Unavailable("customer answered an ownership check without an answer", null);
            }
            return r.get("owned").asBoolean();
        } catch (RestClientException | IllegalStateException e) {
            throw new Unavailable("customer ownership check failed", e);
        }
    }

    @Override
    public String holderName(String tenantId, String partyId) {
        try {
            JsonNode r = client.get().uri("/api/v1/parties/{p}/payment-facts", partyId)
                    .headers(h -> tokens.apply(h, tenantId, partyId)).retrieve().body(JsonNode.class);
            if (r == null || !r.hasNonNull("fullName")) {
                throw new Unavailable("customer answered facts without a name", null);
            }
            return r.get("fullName").asString();
        } catch (RestClientException | IllegalStateException e) {
            throw new Unavailable("customer facts read failed", e);
        }
    }

    /** Only a 404 that carries the customer service's own code means "no such party"; a 404 of a wrong address is an outage. */
    @Override
    public Optional<String> findHolderName(String tenantId, String partyId) {
        try {
            return Optional.of(holderName(tenantId, partyId));
        } catch (Unavailable e) {
            if (e.getCause() instanceof HttpClientErrorException.NotFound n && n.getResponseBodyAsString().contains("PARTY_NOT_FOUND")) {
                return Optional.empty();
            }
            throw e;
        }
    }
}
