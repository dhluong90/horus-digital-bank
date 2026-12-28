package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException;
import com.horus.bap.paymentprocess.application.port.out.PaymentStops;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Reads the stops from {@code GET /api/v2/payment-types} and {@code POST /api/v1/payment-controls/{partyId}:evaluate} of {@code payments}.
 * Only the code is passed on: the text of a block is what an operator wrote.
 */
public class RestPaymentStops implements PaymentStops {

    static final String TYPE_SUSPENDED = "PAYMENT_TYPE_SUSPENDED";
    private static final Set<String> PARTY_STOPS = Set.of("DIGITAL_PAYMENTS_FROZEN", "PAYMENT_BLOCKED");

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestPaymentStops(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    record TypeReply(String paymentType, boolean available) {
    }

    record TypesReply(List<TypeReply> data) {
    }

    record ProblemReply(String code) {
    }

    @Override
    public Optional<String> find(String tenantId, String partyId, String paymentType) {
        TypesReply types = HttpSupport.call("payments", () -> client.get().uri("/api/v2/payment-types")
                .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).retrieve().body(TypesReply.class));
        if (types == null || types.data() == null) {
            throw new DownstreamUnavailableException("payments answered nothing", null);
        }
        // A type payments does not list is not open either.
        if (types.data().stream().noneMatch(t -> paymentType.equals(t.paymentType()) && t.available())) {
            return Optional.of(TYPE_SUSPENDED);
        }
        try {
            HttpSupport.call("payments", () -> client.post().uri("/api/v1/payment-controls/{partyId}:evaluate", partyId)
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, null)).body(Map.of("paymentType", paymentType))
                    .retrieve().toBodilessEntity());
            return Optional.empty();
        } catch (RestClientResponseException e) {
            String code = codeOf(e);
            if (e.getStatusCode().value() == 422 && code != null && PARTY_STOPS.contains(code)) {
                return Optional.of(code);
            }
            throw e;
        }
    }

    private static String codeOf(RestClientResponseException e) {
        try {
            ProblemReply p = e.getResponseBodyAs(ProblemReply.class);
            return p == null ? null : p.code();
        } catch (RuntimeException unreadable) {
            return null;
        }
    }
}
