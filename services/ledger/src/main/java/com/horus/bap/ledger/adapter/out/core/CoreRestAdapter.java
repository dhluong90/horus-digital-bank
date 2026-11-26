package com.horus.bap.ledger.adapter.out.core;

import com.horus.bap.commons.money.Money;
import com.horus.bap.commons.web.Correlation;
import com.horus.bap.ledger.application.port.out.CorePort;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/** Calls the core adapter API (/core/v1). A timeout, a refused connection or a 5xx is "unavailable"; a 4xx is the core's own answer. */
public class CoreRestAdapter implements CorePort {

    private final RestClient http;

    public CoreRestAdapter(RestClient http) {
        this.http = http;
    }

    @Override
    public CoreAccount getAccount(String coreAccountId) {
        JsonNode body = call(() -> http.get().uri("/core/v1/accounts/{id}", coreAccountId).accept(MediaType.APPLICATION_JSON)
                .exchange(CoreRestAdapter::read));
        return new CoreAccount(body.get("accountId").asString(), money(body.get("balance")), money(body.get("availableBalance")));
    }

    @Override
    public CoreHold placeHold(String key, String coreAccountId, Money amount, String reference) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("accountId", coreAccountId);
        request.put("amount", json(amount));
        request.put("reference", reference);
        JsonNode body = post("/core/v1/holds", key, request);
        return new CoreHold(body.get("holdId").asString(), body.get("status").asString());
    }

    @Override
    public CoreHold releaseHold(String key, String coreHoldId) {
        JsonNode body = call(() -> http.post().uri("/core/v1/holds/{id}:release", coreHoldId).header("Idempotency-Key", key)
                .header(Correlation.HEADER, Correlation.current()).exchange(CoreRestAdapter::read));
        return new CoreHold(body.get("holdId").asString(), body.get("status").asString());
    }

    @Override
    public CorePosting postTransfer(String key, String debitCoreAccountId, String creditCoreAccountId, Money amount,
                                    String coreHoldId, String reference) {
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("debitAccountId", debitCoreAccountId);
        request.put("creditAccountId", creditCoreAccountId);
        request.put("amount", json(amount));
        if (coreHoldId != null) {
            request.put("holdId", coreHoldId);
        }
        request.put("reference", reference);
        return new CorePosting(post("/core/v1/postings", key, request).get("postingId").asString());
    }

    private JsonNode post(String path, String key, Object request) {
        return call(() -> http.post().uri(path).header("Idempotency-Key", key).header(Correlation.HEADER, Correlation.current())
                .contentType(MediaType.APPLICATION_JSON).body(request).exchange(CoreRestAdapter::read));
    }

    private static JsonNode call(java.util.function.Supplier<JsonNode> request) {
        try {
            return request.get();
        } catch (CoreUnavailableException | CoreRejectedException e) {
            throw e;
        } catch (RestClientException | IllegalStateException e) {
            throw new CoreUnavailableException("core call failed: " + e.getMessage(), e);
        }
    }

    private static JsonNode read(org.springframework.http.HttpRequest request,
                                 RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) throws java.io.IOException {
        int status = response.getStatusCode().value();
        if (status >= 500) {
            throw new CoreUnavailableException("core answered " + status, null);
        }
        JsonNode body = response.bodyTo(JsonNode.class);
        if (status >= 400) {
            String code = body != null && body.has("code") ? body.get("code").asString() : "CORE_ERROR_" + status;
            String detail = body != null && body.has("title") ? body.get("title").asString() : "core refused";
            throw new CoreRejectedException(code, detail);
        }
        return body;
    }

    private static Map<String, Object> json(Money amount) {
        return Map.of("currency", amount.currency().getCurrencyCode(), "amountMinor", amount.minorUnits());
    }

    private static Money money(JsonNode node) {
        return Money.ofMinor(node.get("currency").asString(), node.get("amountMinor").asLong());
    }
}
