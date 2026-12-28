package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.PaymentHub.HubDown;
import com.horus.bap.payments.application.port.out.ProxyRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code registerProxy} and {@code removeProxyRegistration} of {@code payment-hub-acl} (libs/adapter-sdk/api/payment-hub-acl.yaml).
 * The proxy value is personal data: it is sent in the body only and never appears in a log line or an exception message.
 */
public class RestProxyRegistry implements ProxyRegistry {

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final ObjectMapper json;

    public RestProxyRegistry(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                             ServiceTokenProvider tokens, ObjectMapper json) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
        this.json = json;
    }

    @Override
    public RegisterOutcome register(String tenantId, String idempotencyKey, String customerId, String accountId,
                                    String accountHolderName, String proxyType, String proxyValue) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("proxyType", proxyType);
        body.put("proxyValue", proxyValue);
        body.put("customerId", customerId);
        body.put("accountId", accountId);
        body.put("accountHolderName", accountHolderName);
        try {
            JsonNode r = client.post().uri("/hub/v1/proxy-registrations")
                    .headers(h -> AclClients.headers(h, tokens, tenantId, idempotencyKey))
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
            if (r == null || !r.hasNonNull("registrationId") || !r.hasNonNull("maskedName")) {
                throw new HubDown("payment-hub-acl answered a registration without an id or a masked name", null);
            }
            Instant at = r.hasNonNull("registeredAt") ? Instant.parse(r.get("registeredAt").asString()) : null;
            return new Registered(r.get("registrationId").asString(), r.get("maskedName").asString(), at);
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (AclClients.inFlight(e)) {
                throw new HubDown("payment-hub-acl is still working on this registration key; try again", null);
            }
            if (status == 422 || status == 409) {
                String code = code(e);
                if ("PROXY_ALREADY_REGISTERED".equals(code) || "PROXY_REGISTERED_AT_OTHER_BANK".equals(code)) {
                    return new RegisterRefused(code);
                }
                return new RegisterRefused(code == null ? "PROXY_REGISTRATION_REFUSED" : code);
            }
            throw new HubDown("payment-hub-acl answered a registration with " + status, null);
        } catch (ResourceAccessException e) {
            throw new HubDown("payment-hub-acl did not answer a registration", e);
        }
    }

    @Override
    public void remove(String tenantId, String idempotencyKey, String customerId, String hubRegistrationId) {
        try {
            client.delete().uri(u -> u.path("/hub/v1/proxy-registrations/{id}").queryParam("customerId", customerId).build(hubRegistrationId))
                    .headers(h -> AclClients.headers(h, tokens, tenantId, idempotencyKey)).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                return; // the hub no longer knows it: it is removed
            }
            throw new HubDown("payment-hub-acl answered a removal with " + status, null);
        } catch (ResourceAccessException e) {
            throw new HubDown("payment-hub-acl did not answer a removal", e);
        }
    }

    private String code(RestClientResponseException e) {
        try {
            JsonNode problem = json.readTree(e.getResponseBodyAsByteArray());
            return problem != null && problem.hasNonNull("code") ? problem.get("code").asString() : null;
        } catch (RuntimeException parse) {
            return null;
        }
    }
}
