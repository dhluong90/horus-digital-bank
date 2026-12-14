package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DeviceGateway;
import java.time.Instant;
import java.util.Optional;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/** REST client for {@code GET /api/v1/parties/{partyId}/devices/{deviceId}/facts} of iam, with the service token. */
public class RestDeviceGateway implements DeviceGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestDeviceGateway(RestClient.Builder builder, String iamUrl, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, iamUrl, props);
        this.tokens = tokens;
    }

    private record FactsDto(String deviceId, String status, Instant activatedAt) {
    }

    @Override
    public Optional<DeviceFacts> deviceFacts(String tenantId, String partyId, String deviceId) {
        try {
            FactsDto dto = HttpSupport.call("iam device facts", () -> http.get()
                    .uri("/api/v1/parties/{partyId}/devices/{deviceId}/facts", partyId, deviceId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null))
                    .retrieve().body(FactsDto.class));
            return dto == null || dto.activatedAt() == null ? Optional.empty()
                    : Optional.of(new DeviceFacts(dto.deviceId(), dto.status(), dto.activatedAt()));
        } catch (RestClientResponseException e) {
            if (HttpSupport.is(e, 404)) {
                return Optional.empty();
            }
            throw e;
        }
    }
}
