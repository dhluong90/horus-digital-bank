package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** Builds the clients to the ACLs with bounded timeouts and the service token of {@code payments-svc}. */
final class AclClients {

    private AclClients() {
    }

    static RestClient client(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }

    /**
     * A 409 whose code is {@code IDEMPOTENCY_IN_FLIGHT}: the first request with this key is still running, or another request took the
     * key over. It says nothing about the order or the registration, so it means "try again", never "nothing to do" or "refused".
     */
    static boolean inFlight(RestClientResponseException e) {
        return e.getStatusCode().value() == 409 && "IDEMPOTENCY_IN_FLIGHT".equals(code(e));
    }

    private static final tools.jackson.databind.json.JsonMapper JSON = tools.jackson.databind.json.JsonMapper.builder().build();

    private static String code(RestClientResponseException e) {
        try {
            tools.jackson.databind.JsonNode p = JSON.readTree(e.getResponseBodyAsByteArray());
            return p != null && p.hasNonNull("code") ? p.get("code").asString() : null;
        } catch (RuntimeException parse) {
            return null;
        }
    }

    static void headers(HttpHeaders h, ServiceTokenProvider tokens, String tenantId, String idempotencyKey) {
        tokens.bearer().ifPresent(h::setBearerAuth);
        if (tenantId != null) {
            h.set(ServiceTokenProvider.TENANT_HEADER, tenantId);
        }
        if (idempotencyKey != null) {
            h.set("Idempotency-Key", idempotencyKey);
        }
    }
}
