package com.horus.bap.customer.adapter.out.notify;

import com.horus.bap.commons.web.Correlation;
import com.horus.bap.customer.application.port.out.NotificationPort;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpRequest;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;

/** HTTP client for the notification adapter (/notify/v1). */
public class NotificationRestAdapter implements NotificationPort {

    private final RestClient http;

    public NotificationRestAdapter(RestClient http) {
        this.http = http;
    }

    @Override
    public NotificationReceipt send(String key, NotificationCommand c) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("partyId", c.partyId());
        body.put("channel", c.channel());
        body.put("message", c.message());
        if (c.event() != null) {
            body.put("event", c.event());
        }
        if (c.template() != null) {
            body.put("template", c.template());
        }
        if (c.amount() != null) {
            body.put("amount", Map.of(
                    "currency", c.amount().currency().getCurrencyCode(),
                    "amountMinor", c.amount().minorUnits()));
        }
        if (c.payeeNameMasked() != null) {
            body.put("payeeNameMasked", c.payeeNameMasked());
        }
        if (c.reference() != null) {
            body.put("reference", c.reference());
        }
        JsonNode response = call(() -> http.post()
                .uri("/notify/v1/messages")
                .header("Idempotency-Key", key)
                .header(Correlation.HEADER, Correlation.current())
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .exchange(NotificationRestAdapter::read));
        return new NotificationReceipt(
                response.get("notificationId").asString(),
                response.get("status").asString(),
                Instant.parse(response.get("sentAt").asString()));
    }

    private static JsonNode call(java.util.function.Supplier<JsonNode> request) {
        try {
            return request.get();
        } catch (NotifyUnavailableException | NotifyRejectedException e) {
            throw e;
        } catch (RestClientException | IllegalStateException e) {
            throw new NotifyUnavailableException("notification adapter call failed: " + e.getMessage(), e);
        }
    }

    private static JsonNode read(HttpRequest request,
                                 RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse response) throws IOException {
        int status = response.getStatusCode().value();
        if (status >= 500) {
            throw new NotifyUnavailableException("notify adapter answered " + status, null);
        }
        JsonNode body = response.bodyTo(JsonNode.class);
        if (status >= 400) {
            String code = body != null && body.has("code") ? body.get("code").asString() : "NOTIFY_ERROR_" + status;
            String title = body != null && body.has("title") ? body.get("title").asString() : "notification refused";
            throw new NotifyRejectedException(code, title);
        }
        return body;
    }
}
