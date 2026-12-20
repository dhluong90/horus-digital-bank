package com.horus.bap.payments.adapter.out.iam;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.DeviceBindings;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code GET /api/v1/parties/{partyId}/devices/{deviceId}/facts} of iam, with the {@code payments-svc} token on behalf of the
 * customer. Only the activation time is read; nothing about the device is kept.
 */
public class RestDeviceBindings implements DeviceBindings {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestDeviceBindings(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                              ServiceTokenProvider tokens) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        this.client = builder.baseUrl(baseUrl).requestFactory(factory).build();
        this.tokens = tokens;
    }

    record Facts(String deviceId, String status, Instant activatedAt) {
    }

    @Override
    public Optional<Instant> activatedAt(String tenantId, String partyId, String deviceId) {
        HttpHeaders auth = new HttpHeaders();
        try {
            tokens.apply(auth, tenantId, partyId);
        } catch (RuntimeException e) {
            throw new Unavailable("no service token for iam", e);
        }
        try {
            Facts facts = client.get().uri("/api/v1/parties/{p}/devices/{d}/facts", partyId, deviceId).headers(h -> h.addAll(auth))
                    .retrieve().body(Facts.class);
            return facts == null || facts.activatedAt() == null || !"ACTIVE".equalsIgnoreCase(facts.status()) ? Optional.empty()
                    : Optional.of(facts.activatedAt());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw new Unavailable("iam device facts answered " + e.getStatusCode().value(), null);
        } catch (RestClientException e) {
            throw new Unavailable("iam device facts not reachable", null);
        }
    }
}
