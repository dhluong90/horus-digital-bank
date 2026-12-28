package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreHolds;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;

/** {@code core-acl} holds over HTTP (libs/adapter-sdk/api/core-acl.yaml), used only in pattern B (D-080). */
public class RestCoreHolds implements CoreHolds {

    private static final Logger LOG = LoggerFactory.getLogger(RestCoreHolds.class);

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestCoreHolds(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                         ServiceTokenProvider tokens) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
    }

    @Override
    public PlaceOutcome place(String tenantId, String paymentId, String accountId, Money amount, Instant expiresAt) {
        try {
            JsonNode hold = client.post().uri("/core/v1/holds")
                    .headers(h -> AclClients.headers(h, tokens, tenantId, "hold:" + paymentId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("accountId", accountId, "reference", paymentId, "purpose", "PAYMENT", "expiresAt", expiresAt.toString(),
                            "amount", Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits())))
                    .retrieve().body(JsonNode.class);
            if (hold == null || !hold.hasNonNull("holdId")) {
                throw new IllegalStateException("core-acl answered without a hold id");
            }
            return new Placed(hold.get("holdId").asString());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 422) {
                return new Insufficient("INSUFFICIENT_FUNDS", "The available balance does not cover the amount.");
            }
            throw e;
        }
    }

    @Override
    public void release(String tenantId, String holdId, String paymentId) {
        try {
            client.post().uri("/core/v1/holds/{holdId}:release", holdId)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, "release:" + holdId))
                    .retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 404 || (status == 409 && !AclClients.inFlight(e))) {
                // Gone or consumed: nothing left to release. A consumed hold means the money moved; the order is not failed by this.
                LOG.warn("hold {} of order {} not released: core-acl answered {}", holdId, paymentId, status);
                return;
            }
            throw e;
        }
    }
}
