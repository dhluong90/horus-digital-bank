package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable;
import com.horus.bap.payments.application.port.out.CoreLiens;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** {@code core-acl} liens over HTTP (libs/adapter-sdk/api/core-acl.yaml 1.2.0, placeCoreLien, releaseCoreLien, listCoreLiens). */
public class RestCoreLiens implements CoreLiens {

    /** Why the funds are locked, for the core's records; the core does not interpret it. */
    static final String REASON = "MONEY_LOCK";

    /** The most liens listCoreLiens returns in one answer (core-acl 1.2.0); a larger limit is refused with 422. */
    static final int LIST_LIMIT = 50;

    private final RestClient client;
    private final ServiceTokenProvider tokens;
    private final ObjectMapper json;

    public RestCoreLiens(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                         ServiceTokenProvider tokens, ObjectMapper json) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
        this.json = json;
    }

    @Override
    public PlaceOutcome place(String tenantId, String lockId, String accountId, Money amount, String releaseRestriction,
                              String idempotencyKey) {
        try {
            JsonNode lien = client.post().uri("/core/v1/liens")
                    .headers(h -> AclClients.headers(h, tokens, tenantId, idempotencyKey))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("accountId", accountId, "reference", lockId, "reason", REASON,
                            "releaseRestriction", releaseRestriction,
                            "amount", Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits())))
                    .retrieve().body(JsonNode.class);
            if (lien == null || !lien.hasNonNull("lienId")) {
                throw new CoreUnavailable("core-acl answered without a lien id", null);
            }
            return new Placed(lien.get("lienId").asString());
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 422) {
                String code = problemCode(e);
                return new Refused("CORE_INSUFFICIENT_FUNDS".equals(code) ? "INSUFFICIENT_FUNDS" : code);
            }
            throw new CoreUnavailable("core-acl answered " + e.getStatusCode().value(), e);
        } catch (RestClientException e) {
            throw new CoreUnavailable("core-acl not reachable", e);
        }
    }

    @Override
    public boolean release(String tenantId, String lienId, String satisfiedRestriction) {
        try {
            client.post().uri("/core/v1/liens/{lienId}:release", lienId)
                    .headers(h -> AclClients.headers(h, tokens, tenantId, "lien-release-" + lienId))
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("satisfiedRestriction", satisfiedRestriction))
                    .retrieve().toBodilessEntity();
            return true;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 409 && "CORE_LIEN_STATE_CONFLICT".equals(problemCode(e))) {
                return false; // expired: the funds are free already
            }
            throw new CoreUnavailable("core-acl answered " + e.getStatusCode().value() + " " + problemCode(e), e);
        } catch (RestClientException e) {
            throw new CoreUnavailable("core-acl not reachable", e);
        }
    }

    @Override
    public List<Lien> list(String tenantId, String accountId) {
        try {
            JsonNode body = client.get().uri(u -> u.path("/core/v1/liens").queryParam("accountId", accountId).queryParam("limit", LIST_LIMIT).build())
                    .headers(h -> AclClients.headers(h, tokens, tenantId, null))
                    .retrieve().body(JsonNode.class);
            List<Lien> out = new ArrayList<>();
            if (body != null && body.has("data")) {
                for (JsonNode l : body.get("data")) {
                    JsonNode a = l.get("amount");
                    out.add(new Lien(l.get("lienId").asString(), l.path("reference").asString(""),
                            Money.ofMinor(a.get("currency").asString(), a.get("amountMinor").asLong()), l.get("status").asString()));
                }
            }
            return out;
        } catch (RestClientException | NullPointerException e) {
            throw new CoreUnavailable("core-acl liens could not be read", e);
        }
    }

    private String problemCode(RestClientResponseException e) {
        try {
            JsonNode p = json.readTree(e.getResponseBodyAsByteArray());
            return p != null && p.hasNonNull("code") ? p.get("code").asString() : "UNKNOWN";
        } catch (RuntimeException parse) {
            return "UNKNOWN";
        }
    }
}
