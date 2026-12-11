package com.horus.bap.paymentsbff.adapter.out.payments;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.adapter.out.UpstreamErrors;
import com.horus.bap.paymentsbff.application.port.out.ProxyRegistrationsGateway;
import com.horus.bap.paymentsbff.domain.model.ProxyRegistration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls payments {@code /api/v1/proxy-registrations}. Its codes are mapped by {@link UpstreamErrors}; no retry; nothing the customer typed is logged. */
public class RestProxyRegistrationsGateway implements ProxyRegistrationsGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestProxyRegistrationsGateway(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RegistrationDto(String registrationId, String proxyType, String maskedProxy, String accountId, String maskedName,
                           Instant registeredAt) {
        ProxyRegistration toDomain() {
            return new ProxyRegistration(registrationId, proxyType, maskedProxy, accountId, maskedName, registeredAt);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record RegistrationList(List<RegistrationDto> registrations) {
    }

    @Override
    public Registered register(String tenantId, String customerId, String idempotencyKey, String proxyType, String proxyValue,
                               String accountId, String stepUpToken) {
        try {
            ResponseEntity<RegistrationDto> r = client.post().uri("/api/v1/proxy-registrations").headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey)
                    .body(Map.of("proxyType", proxyType, "proxyValue", proxyValue, "accountId", accountId, "stepUpToken", stepUpToken))
                    .retrieve().toEntity(RegistrationDto.class);
            return new Registered(r.getBody().toDomain(), r.getStatusCode().value() == 200);
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public List<ProxyRegistration> list(String tenantId, String customerId) {
        try {
            return client.get().uri("/api/v1/proxy-registrations").headers(h -> tokens.apply(h, tenantId, customerId)).retrieve()
                    .body(RegistrationList.class).registrations().stream().map(RegistrationDto::toDomain).toList();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }

    @Override
    public void remove(String tenantId, String customerId, String idempotencyKey, String registrationId) {
        try {
            client.delete().uri("/api/v1/proxy-registrations/{id}", registrationId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            throw UpstreamErrors.of(e, json);
        } catch (ResourceAccessException e) {
            throw UpstreamErrors.unreachable(e);
        }
    }
}
