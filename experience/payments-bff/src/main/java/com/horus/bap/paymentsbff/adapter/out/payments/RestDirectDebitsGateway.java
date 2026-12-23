package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.DirectDebitsGateway;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess.Refused;
import com.horus.bap.paymentsbff.domain.model.DirectDebit;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Amount;
import com.horus.bap.paymentsbff.domain.model.DirectDebit.Debit;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/**
 * Calls payments {@code /api/v1/mandates}. Its codes are mapped by {@link UpstreamErrors}; no retry. A {@code 504} means the hub did
 * not answer a change in time, so the result is not known: the customer is told to check before trying again, never "failed".
 */
public class RestDirectDebitsGateway implements DirectDebitsGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestDirectDebitsGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MandateDto(String mandateId, String status, String accountId, String billerId, String billerName, String billerReference,
                      Amount requestedLimit, Amount perDebitLimit, Instant requestedAt, Instant requestExpiresAt, Instant decidedAt,
                      String endedBy, boolean suspended, boolean cancelling, List<Debit> recentDebits) {
        DirectDebit toDomain() {
            return new DirectDebit(mandateId, status, accountId, billerId, billerName, billerReference, requestedLimit, perDebitLimit,
                    requestedAt, requestExpiresAt, decidedAt, endedBy, suspended, cancelling, recentDebits == null ? List.of() : recentDebits);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MandateList(List<MandateDto> mandates) {
    }

    @Override
    public List<DirectDebit> list(String tenantId, String customerId) {
        return call(() -> client.get().uri("/api/v1/mandates").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                .body(MandateList.class).mandates().stream().map(MandateDto::toDomain).toList());
    }

    @Override
    public DirectDebit get(String tenantId, String customerId, String mandateId) {
        return call(() -> client.get().uri("/api/v1/mandates/{id}", mandateId).headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                .body(MandateDto.class).toDomain());
    }

    @Override
    public Done approve(String tenantId, String customerId, String key, String mandateId, Amount limit, String stepUpToken) {
        return post(tenantId, customerId, key, mandateId, "approve", body(limit, stepUpToken));
    }

    @Override
    public Done reject(String tenantId, String customerId, String key, String mandateId) {
        return post(tenantId, customerId, key, mandateId, "reject", null);
    }

    @Override
    public Done setLimit(String tenantId, String customerId, String key, String mandateId, Amount limit, String stepUpToken) {
        return post(tenantId, customerId, key, mandateId, "set-limit", body(limit, stepUpToken));
    }

    @Override
    public Done cancel(String tenantId, String customerId, String key, String mandateId, String stepUpToken) {
        return post(tenantId, customerId, key, mandateId, "cancel", Map.of("stepUpToken", stepUpToken));
    }

    private Done post(String tenantId, String customerId, String key, String mandateId, String verb, Map<String, Object> body) {
        return call(() -> {
            RestClient.RequestBodySpec spec = client.post().uri("/api/v1/mandates/{id}:" + verb, mandateId)
                    .headers(h -> tokens.apply(h, tenantId, customerId)).header("Idempotency-Key", key);
            ResponseEntity<MandateDto> r = (body == null ? spec : spec.body(body)).retrieve().toEntity(MandateDto.class);
            return new Done(r.getBody().toDomain(), "true".equals(r.getHeaders().getFirst("Idempotency-Replayed")));
        });
    }

    private static Map<String, Object> body(Amount limit, String stepUpToken) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("perDebitLimit", Map.of("currency", limit.currency(), "amountMinor", limit.amountMinor()));
        if (stepUpToken != null) {
            b.put("stepUpToken", stepUpToken);
        }
        return b;
    }

    private <T> T call(Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 504) {
                throw new Refused(504, "MANDATE_RESULT_UNKNOWN",
                        "The bank did not answer in time, so we do not know if this went through. Open your direct debits to check before you try again.", null);
            }
            if (e.getStatusCode().value() == 503 && e.getResponseBodyAsString().contains("HUB_UNAVAILABLE")) {
                throw new Refused(503, "MANDATE_UNAVAILABLE", "Direct debits are not available just now. Nothing was changed. Try again in a moment.", 5);
            }
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
