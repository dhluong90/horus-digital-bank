package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.ScreeningExemptionGateway;
import java.util.List;
import org.springframework.web.client.RestClient;

/** REST client for {@code POST /api/v1/screening-exemptions} of payments (#309, D-110), with the service token. */
public class RestScreeningExemptionGateway implements ScreeningExemptionGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestScreeningExemptionGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    private record Body(String paymentId, String customerId, String debtorAccountId, String creditorAccountId, String ruleId,
                        List<String> ownAccountProducts) {
    }

    @Override
    public void record(String tenantId, String idempotencyKey, String paymentId, String customerId, String debtorAccountId,
                       String creditorAccountId, String ruleId, List<String> ownAccountProducts) {
        HttpSupport.call("payments screening exemption", () -> http.post().uri("/api/v1/screening-exemptions")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new Body(paymentId, customerId, debtorAccountId, creditorAccountId, ruleId, ownAccountProducts))
                .retrieve().toBodilessEntity());
    }
}
