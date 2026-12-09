package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import java.time.Duration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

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
