package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import java.time.Instant;
import java.util.List;
import org.springframework.web.client.RestClient;

/** REST client for {@code /api/v1/callback-holds} of payments (#304, D-105), with the service token. */
public class RestCallBackHoldGateway implements CallBackHoldGateway {

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestCallBackHoldGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    private record OpenBody(String paymentId, String partyId, String reservationId, MoneyDto amount, int score, List<String> signals,
                            Instant callBackBy, Instant holdExpiresAt) {
    }

    private record StateDto(String status, Instant callBackBy, Instant holdExpiresAt) {
    }

    @Override
    public Hold open(String tenantId, String idempotencyKey, String paymentId, String partyId, String reservationId, Money amount,
                     int score, List<String> signals, Instant callBackBy, Instant holdExpiresAt) {
        StateDto dto = HttpSupport.call("payments call-back hold", () -> http.post().uri("/api/v1/callback-holds")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, idempotencyKey))
                .body(new OpenBody(paymentId, partyId, reservationId, MoneyDto.of(amount), score, signals, callBackBy, holdExpiresAt))
                .retrieve().body(StateDto.class));
        return hold(dto);
    }

    @Override
    public Hold settle(String tenantId, String paymentId) {
        StateDto dto = HttpSupport.call("payments call-back hold", () -> http.post().uri("/api/v1/callback-holds/{id}:settle", paymentId)
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, paymentId + ":scam:settle"))
                .retrieve().body(StateDto.class));
        return hold(dto);
    }

    private static Hold hold(StateDto dto) {
        if (dto == null || dto.status() == null) {
            throw new DownstreamUnavailableException("payments call-back hold answered without a state", null);
        }
        return new Hold(dto.status(), dto.callBackBy(), dto.holdExpiresAt());
    }
}
