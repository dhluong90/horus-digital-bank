package com.horus.bap.payments.adapter.out.iam;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CustomerStepUp;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * iam {@code consumeStepUp} over HTTP ({@code services/iam/api/openapi.yaml}). Called with the {@code payments-svc} token, which
 * holds {@code svc:iam.step-up.consume} and {@code svc:on-behalf}; the customer goes in {@code X-Customer-Id}. Fails closed:
 * anything but iam's 200 or its 4xx problem answer is {@link Unavailable}.
 */
public class RestCustomerStepUp implements CustomerStepUp {

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final ObjectMapper json;

    public RestCustomerStepUp(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                              ServiceTokenProvider tokens, ObjectMapper json) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        this.client = builder.baseUrl(baseUrl).requestFactory(factory).build();
        this.tokens = tokens;
        this.json = json;
    }

    @Override
    public Outcome consume(String tenantId, String customerId, String idempotencyKey, String stepUpToken, String action,
                           Map<String, String> binding) {
        HttpHeaders auth = new HttpHeaders();
        try {
            tokens.apply(auth, tenantId, customerId);
        } catch (RuntimeException e) {
            throw new Unavailable("no service token for iam", e);
        }
        try {
            JsonNode body = client.post().uri("/api/v1/step-ups/consume")
                    .headers(h -> h.addAll(auth))
                    .header("Idempotency-Key", idempotencyKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("stepUpToken", stepUpToken, "action", action, "binding", binding))
                    .retrieve().body(JsonNode.class);
            return consumed(body);
        } catch (RestClientResponseException e) {
            return refusedOrUnavailable(e);
        } catch (RestClientException e) {
            // Unreachable or timed out: nothing can be signed.
            throw new Unavailable("iam step-up not reachable", e);
        }
    }

    private static Consumed consumed(JsonNode body) {
        if (body == null || !body.hasNonNull("authorisationRef") || !body.hasNonNull("authMethod") || !body.hasNonNull("verifiedAt")) {
            throw new Unavailable("iam answered 200 without authorisationRef, authMethod and verifiedAt", null);
        }
        try {
            return new Consumed(body.get("authorisationRef").asString(), body.get("authMethod").asString(),
                    Instant.parse(body.get("verifiedAt").asString()));
        } catch (DateTimeParseException e) {
            throw new Unavailable("iam answered an unreadable verifiedAt", e);
        }
    }

    private Outcome refusedOrUnavailable(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (!e.getStatusCode().is4xxClientError() || status == 401 || status == 403 || status == 429) {
            // 5xx, or iam refused our service token: not the customer's fault, and not a usable answer.
            throw new Unavailable("iam answered " + status, e);
        }
        String code;
        try {
            JsonNode problem = json.readTree(e.getResponseBodyAsByteArray());
            code = problem != null && problem.hasNonNull("code") ? problem.get("code").asString() : null;
        } catch (RuntimeException parse) {
            code = null;
        }
        if (code == null) {
            // A 4xx without iam's problem body came from something in front of iam, not from iam.
            throw new Unavailable("iam answered " + status + " without a problem code", e);
        }
        return new Refused(code);
    }
}
