package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.application.port.out.DuplicateLookup;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.web.client.RestClient;

/** {@code GET /api/v2/payment-orders/{id}/duplicate} of {@code payments} with the service token of payment-process. */
public class RestDuplicateLookup implements DuplicateLookup {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestDuplicateLookup(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    record EarlierReply(String paymentId, String paymentType, MoneyDto amount, String payeeNameMasked, Instant createdAt) {
    }

    record CheckReply(boolean duplicate, EarlierReply earlier) {
    }

    @Override
    public Optional<Earlier> find(String tenantId, String paymentId, Duration window) {
        CheckReply r = HttpSupport.call("payments", () -> client.get()
                .uri("/api/v2/payment-orders/{id}/duplicate?windowSeconds={w}", paymentId, window.toSeconds())
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(CheckReply.class));
        if (r == null) {
            throw new com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException("payments answered nothing", null);
        }
        if (!r.duplicate() || r.earlier() == null) {
            return Optional.empty();
        }
        EarlierReply e = r.earlier();
        Money amount = e.amount().toMoney();
        return Optional.of(new Earlier(e.paymentId(), e.paymentType(), amount, e.payeeNameMasked(), e.createdAt()));
    }
}
