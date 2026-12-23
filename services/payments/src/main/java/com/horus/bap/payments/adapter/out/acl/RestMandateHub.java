package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.MandateHub;
import com.horus.bap.payments.application.port.out.PaymentHub.HubDown;
import com.horus.bap.payments.application.port.out.PaymentHub.HubTimeout;
import com.horus.bap.payments.domain.model.Mandate;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The mandate operations of {@code payment-hub-acl} (libs/adapter-sdk/api/payment-hub-acl.yaml): listMandates, getMandate,
 * approveMandate, setMandateLimit, rejectMandate, cancelMandate. A read timeout on a write means the outcome is unknown, so it is
 * a {@link HubTimeout}; a refused connection or a {@code 503} is a {@link HubDown} (nothing reached the hub). A {@code 404} is
 * "missing" whatever the reason, because the hub answers another customer's mandate the same as an unknown one.
 */
public class RestMandateHub implements MandateHub {

    private static final Set<String> REFUSALS = Set.of("MANDATE_STATE_CONFLICT", "MANDATE_REQUEST_EXPIRED", "MANDATE_LIMIT_EXCEEDS_REQUEST");

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final ObjectMapper json;

    public RestMandateHub(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                          ServiceTokenProvider tokens, ObjectMapper json) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
        this.json = json;
    }

    @Override
    public List<Mandate> list(String tenantId, String customerId) {
        JsonNode r = read(() -> client.get().uri(u -> u.path("/hub/v1/mandates").queryParam("customerId", customerId).build())
                .headers(h -> AclClients.headers(h, tokens, tenantId, null)).retrieve().body(JsonNode.class));
        List<Mandate> out = new ArrayList<>();
        if (r != null) {
            r.path("mandates").forEach(n -> out.add(mandate(n)));
        }
        return out;
    }

    @Override
    public Optional<Mandate> get(String tenantId, String customerId, String mandateId) {
        try {
            JsonNode r = read(() -> client.get()
                    .uri(u -> u.path("/hub/v1/mandates/{id}").queryParam("customerId", customerId).build(mandateId))
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null)).retrieve().body(JsonNode.class));
            return Optional.of(mandate(r));
        } catch (NotFound e) {
            return Optional.empty();
        }
    }

    @Override
    public Outcome approve(String tenantId, String idempotencyKey, String customerId, String mandateId, Money perDebitLimit) {
        return write(tenantId, idempotencyKey, mandateId, "approve", body(customerId, perDebitLimit, null));
    }

    @Override
    public Outcome setLimit(String tenantId, String idempotencyKey, String customerId, String mandateId, Money perDebitLimit,
                            String stepUpReference) {
        return write(tenantId, idempotencyKey, mandateId, "set-limit", body(customerId, perDebitLimit, stepUpReference));
    }

    @Override
    public Outcome reject(String tenantId, String idempotencyKey, String customerId, String mandateId) {
        return write(tenantId, idempotencyKey, mandateId, "reject", body(customerId, null, null));
    }

    @Override
    public Outcome cancel(String tenantId, String idempotencyKey, String customerId, String mandateId) {
        return write(tenantId, idempotencyKey, mandateId, "cancel", body(customerId, null, null));
    }

    private Outcome write(String tenantId, String key, String mandateId, String verb, Map<String, Object> body) {
        try {
            JsonNode r = client.post().uri("/hub/v1/mandates/{id}:" + verb, mandateId)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, key)).contentType(MediaType.APPLICATION_JSON).body(body)
                    .retrieve().body(JsonNode.class);
            return new Changed(mandate(r));
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                return new Missing();
            }
            if (status == 409 || status == 422) {
                String code = code(e);
                if (code != null && REFUSALS.contains(code)) {
                    return new Refused(code);
                }
            }
            if (status == 504) {
                throw new HubTimeout("payment-hub-acl answered a mandate change with 504", null);
            }
            throw new HubDown("payment-hub-acl answered a mandate change with " + status, null);
        } catch (ResourceAccessException e) {
            if (e.getCause() instanceof SocketTimeoutException) {
                throw new HubTimeout("payment-hub-acl did not answer a mandate change in time", e);
            }
            throw new HubDown("payment-hub-acl did not answer a mandate change", e);
        }
    }

    private JsonNode read(java.util.function.Supplier<JsonNode> call) {
        try {
            JsonNode r = call.get();
            if (r == null) {
                throw new HubDown("payment-hub-acl answered a mandate read with no body", null);
            }
            return r;
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404) {
                throw new NotFound();
            }
            if (status == 504) {
                throw new HubTimeout("payment-hub-acl answered a mandate read with 504", null);
            }
            throw new HubDown("payment-hub-acl answered a mandate read with " + status, null);
        } catch (ResourceAccessException e) {
            if (e.getCause() instanceof SocketTimeoutException) {
                throw new HubTimeout("payment-hub-acl did not answer a mandate read in time", e);
            }
            throw new HubDown("payment-hub-acl did not answer a mandate read", e);
        }
    }

    private static final class NotFound extends RuntimeException {
        NotFound() {
            super(null, null, false, false);
        }
    }

    private static Map<String, Object> body(String customerId, Money limit, String stepUpReference) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("customerId", customerId);
        if (limit != null) {
            b.put("perDebitLimit", Map.of("currency", limit.currency().getCurrencyCode(), "amountMinor", limit.minorUnits()));
        }
        if (stepUpReference != null) {
            b.put("stepUpReference", stepUpReference);
        }
        return b;
    }

    static Mandate mandate(JsonNode n) {
        if (n == null || !n.hasNonNull("mandateId") || !n.hasNonNull("status") || !n.hasNonNull("requestedLimit")) {
            throw new HubDown("payment-hub-acl answered a mandate without an id, status or requested limit", null);
        }
        return new Mandate(n.get("mandateId").asString(), n.path("version").asLong(1), Mandate.Status.valueOf(n.get("status").asString()),
                n.path("customerId").asString(), n.path("accountId").asString(), n.path("billerId").asString(),
                n.path("billerName").asString(), text(n, "billerReference"), money(n.get("requestedLimit")), money(n.get("perDebitLimit")),
                instant(n, "requestedAt"), instant(n, "requestExpiresAt"), instant(n, "decidedAt"), text(n, "endedBy"),
                n.path("suspended").asBoolean(false));
    }

    private static Money money(JsonNode m) {
        return m == null || m.isNull() ? null : Money.ofMinor(m.get("currency").asString(), m.get("amountMinor").asLong());
    }

    private static Instant instant(JsonNode n, String field) {
        return n.hasNonNull(field) ? Instant.parse(n.get(field).asString()) : null;
    }

    private static String text(JsonNode n, String field) {
        return n.hasNonNull(field) ? n.get(field).asString() : null;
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
