package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.CustomerLimitsGateway;
import com.horus.bap.paymentsbff.domain.model.CustomerLimit;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls payments {@code /api/v1/customer-limits}. Its codes are mapped by {@link UpstreamErrors}; no retry; the step-up token is never logged. */
public class RestCustomerLimitsGateway implements CustomerLimitsGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestCustomerLimitsGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record MoneyDto(String currency, long amountMinor) {
        static Money toDomain(MoneyDto m) {
            return m == null ? null : Money.ofMinor(m.currency(), m.amountMinor());
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LimitDto(String limitType, String currency, MoneyDto bankMaximum, MoneyDto limit, MoneyDto used, MoneyDto pendingLimit,
                    Instant pendingRequestedAt, Instant pendingEffectiveAt) {
        CustomerLimit toDomain() {
            return new CustomerLimit(limitType, currency, MoneyDto.toDomain(bankMaximum), MoneyDto.toDomain(limit), MoneyDto.toDomain(used),
                    MoneyDto.toDomain(pendingLimit), pendingRequestedAt, pendingEffectiveAt);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record LimitList(List<LimitDto> limits) {
    }

    @Override
    public List<CustomerLimit> list(String tenantId, String customerId) {
        try {
            return client.get().uri("/api/v1/customer-limits").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(LimitList.class).limits().stream().map(LimitDto::toDomain).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public Changed set(String tenantId, String customerId, String idempotencyKey, String limitType, Money limit, String stepUpToken) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("limit", Map.of("currency", limit.currency().getCurrencyCode(), "amountMinor", limit.minorUnits()));
        if (stepUpToken != null) {
            body.put("stepUpToken", stepUpToken);
        }
        return post("/api/v1/customer-limits/{type}:set", limitType, tenantId, customerId, idempotencyKey, body);
    }

    @Override
    public Changed cancelRaise(String tenantId, String customerId, String idempotencyKey, String limitType) {
        return post("/api/v1/customer-limits/{type}:cancel-raise", limitType, tenantId, customerId, idempotencyKey, null);
    }

    private Changed post(String path, String limitType, String tenantId, String customerId, String idempotencyKey, Object body) {
        try {
            RestClient.RequestBodySpec spec = client.post().uri(path, limitType).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey);
            ResponseEntity<LimitDto> r = (body == null ? spec : spec.body(body)).retrieve().toEntity(LimitDto.class);
            return new Changed(r.getBody().toDomain(), r.getHeaders().getFirst("Idempotency-Replayed") != null);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
