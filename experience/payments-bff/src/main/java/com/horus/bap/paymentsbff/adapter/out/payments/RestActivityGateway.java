package com.horus.bap.paymentsbff.adapter.out.payments;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.ActivityGateway;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Calls payments alerts, recalls, activity and receipts. No retry; a failure becomes a BFF error with fixed words. */
public class RestActivityGateway implements ActivityGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestActivityGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @Override
    public JsonNode alerts(String tenantId, String customerId, String cursor, Integer limit) {
        return get(tenantId, customerId, UriComponentsBuilder.fromPath("/api/v1/payment-alerts").queryParamIfPresent("cursor",
                java.util.Optional.ofNullable(cursor)).queryParamIfPresent("limit", java.util.Optional.ofNullable(limit)));
    }

    @Override
    public JsonNode requestRecall(String tenantId, String customerId, String idempotencyKey, String paymentId, String reason, String evidence,
                                  String stepUpToken, String deviceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("paymentId", paymentId);
        body.put("reason", reason);
        if (evidence != null && !evidence.isBlank()) {
            body.put("evidence", evidence);
        }
        if (stepUpToken != null && !stepUpToken.isBlank()) {
            body.put("stepUpToken", stepUpToken);
        }
        try {
            return client.post().uri("/api/v1/payment-recalls").headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).headers(h -> device(h, deviceId)).body(body).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public JsonNode recallReasons(String tenantId, String customerId) {
        return get(tenantId, customerId, UriComponentsBuilder.fromPath("/api/v1/payment-recalls/reasons"));
    }

    private static void device(org.springframework.http.HttpHeaders h, String deviceId) {
        if (deviceId != null && !deviceId.isBlank()) {
            h.set("X-Device-Id", deviceId);
        }
    }

    @Override
    public JsonNode recallOf(String tenantId, String customerId, String paymentId) {
        return get(tenantId, customerId, UriComponentsBuilder.fromPath("/api/v1/payment-recalls").queryParam("paymentId", paymentId));
    }

    @Override
    public JsonNode activity(String tenantId, String customerId, String accountId, String cursor, Integer limit) {
        return get(tenantId, customerId, UriComponentsBuilder.fromPath("/api/v1/accounts/{a}/activity").queryParamIfPresent("cursor",
                java.util.Optional.ofNullable(cursor)).queryParamIfPresent("limit", java.util.Optional.ofNullable(limit)), accountId);
    }

    @Override
    public JsonNode entry(String tenantId, String customerId, String accountId, String reference) {
        return get(tenantId, customerId, UriComponentsBuilder.fromPath("/api/v1/accounts/{a}/activity/entry").queryParam("reference", "{r}"),
                accountId, reference);
    }

    @Override
    public JsonNode receipt(String tenantId, String customerId, String paymentId, String deviceId) {
        return get(tenantId, customerId, deviceId, UriComponentsBuilder.fromPath("/api/v1/payment-orders/{p}/receipt"), paymentId);
    }

    private JsonNode get(String tenantId, String customerId, UriComponentsBuilder uri, Object... vars) {
        return get(tenantId, customerId, null, uri, vars);
    }

    private JsonNode get(String tenantId, String customerId, String deviceId, UriComponentsBuilder uri, Object... vars) {
        try {
            return client.get().uri(uri.build().toUriString(), vars).headers(h -> {
                tokens.apply(h, tenantId, customerId);
                device(h, deviceId);
            }).retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
