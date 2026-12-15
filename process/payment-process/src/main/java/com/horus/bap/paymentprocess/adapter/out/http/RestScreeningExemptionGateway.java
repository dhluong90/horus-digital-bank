package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway;
import org.springframework.web.client.RestClient;

/** REST client for {@code POST /api/v1/screening-exemptions} of payments (#309, D-110), with the service token. */
public class RestScreeningExemptionGateway implements ScreeningExemptionGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestScreeningExemptionGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    private record Body(String paymentId, String customerId, String debtorAccountId, String creditorAccountId) {
    }

    @Override
    public void record(String tenantId, String idempotencyKey, String paymentId, String customerId, String debtorAccountId,
                       String creditorAccountId) {
        HttpSupport.call("payments screening exemption", () -> http.post().uri("/api/v1/screening-exemptions")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new Body(paymentId, customerId, debtorAccountId, creditorAccountId))
                .retrieve().toBodilessEntity());
    }
}
