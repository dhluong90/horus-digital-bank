package com.horus.bap.paymentsbff.adapter.out.payments;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.OverseasGateway;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Calls payments {@code POST /api/v2/fx-quotes}, {@code GET /api/v2/overseas/corridors} and {@code GET /api/v2/payment-orders/{id}/tracking}. */
public class RestOverseasGateway implements OverseasGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestOverseasGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @Override
    public JsonNode quote(String tenantId, String customerId, Map<String, Object> body) {
        Map<String, Object> sent = new LinkedHashMap<>(body);
        sent.remove("partyId"); // payments takes the customer from the token the call is made on behalf of
        try {
            return client.post().uri("/api/v2/fx-quotes").headers(h -> tokens.apply(h, tenantId, customerId)).body(sent).retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public JsonNode corridors(String tenantId, String customerId) {
        try {
            return client.get().uri("/api/v2/overseas/corridors").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public JsonNode tracking(String tenantId, String customerId, String paymentId) {
        try {
            return client.get().uri("/api/v2/payment-orders/{id}/tracking", paymentId)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).retrieve().body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
