package com.horus.bap.payments.adapter.out.acl;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.payments.application.port.out.HubRecalls;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * {@code POST /hub/v1/payment-orders/{endToEndId}:recall} of {@code payment-hub-acl} (libs/adapter-sdk/api/payment-hub-acl.yaml).
 * The Idempotency-Key is the recall case id, so a repeat of a lost call returns the first answer.
 */
public class RestHubRecalls implements HubRecalls {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestHubRecalls(RestClient.Builder builder, String baseUrl, Duration connectTimeout, Duration readTimeout,
                          ServiceTokenProvider tokens) {
        this.client = AclClients.client(builder, baseUrl, connectTimeout, readTimeout);
        this.tokens = tokens;
    }

    record RecallReply(String recallId) {
    }

    @Override
    public Outcome request(String tenantId, Request r) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reason", r.isoReason());
        body.put("caseReference", r.caseReference());
        if (r.additionalInformation() != null && !r.additionalInformation().isBlank()) {
            body.put("additionalInformation", r.additionalInformation());
        }
        try {
            RecallReply reply = client.post().uri("/hub/v1/payment-orders/{e2e}:recall", r.endToEndId())
                    .headers(h -> AclClients.headers(h, tokens, tenantId, r.recallKey()))
                    .contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(RecallReply.class);
            if (reply == null || reply.recallId() == null) {
                return new Unavailable("payment-hub-acl answered a recall without an id");
            }
            return new Sent(reply.recallId());
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            if (status == 422) {
                return new Refused("RECALL_NOT_ALLOWED");
            }
            if (status == 404) {
                return new Refused("PAYMENT_ORDER_NOT_FOUND");
            }
            return new Unavailable("payment-hub-acl answered " + status);
        } catch (ResourceAccessException e) {
            return new NoAnswer("payment-hub-acl did not answer");
        } catch (RestClientException e) {
            // Whatever the hub sent that cannot be read stays out of the log and out of the audit.
            return new Unavailable("payment-hub-acl answered something unreadable");
        }
    }
}
