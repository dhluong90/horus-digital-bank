package com.horus.bap.paymentprocess.adapter.out.http;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.application.port.out.RuleDecisionSink;
import com.horus.bap.paymentprocess.domain.model.RuleDecisionRecord;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

/**
 * Posts a rule decision to {@code POST /api/v1/payment-orders/{paymentId}/rule-decisions} of payments with the service's own token (client
 * credentials; this call has no scope or audience of its own yet). The idempotency key is the decision key, which payments also uses to record one row per decision (#329).
 */
public class RestRuleDecisionSink implements RuleDecisionSink {

    private final RestClient client;
    private final ServiceTokenProvider tokens;

    public RestRuleDecisionSink(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.client = HttpSupport.client(builder, props.paymentsUrl(), props);
        this.tokens = tokens;
    }

    @Override
    public void post(RuleDecisionRecord d) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decisionKey", d.decisionKey());
        body.put("stage", d.stage());
        body.put("ruleSet", d.ruleSet());
        body.put("ruleSetVersion", d.ruleSetVersion());
        if (d.ruleId() != null) {
            body.put("ruleId", d.ruleId());
        }
        body.put("outcome", d.outcome());
        if (d.summary() != null) {
            body.put("summary", d.summary());
        }
        if (d.publishedAt() != null) {
            body.put("publishedAt", d.publishedAt().toString());
        }
        body.put("decidedAt", d.decidedAt().toString());
        try {
            HttpSupport.call("payments", () -> client.post()
                    .uri("/api/v1/payment-orders/{paymentId}/rule-decisions", d.paymentId())
                    .headers(h -> HttpSupport.headers(h, tokens, d.tenantId(), null, d.decisionKey()))
                    .body(body)
                    .retrieve()
                    .toBodilessEntity());
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            // 404: the order may not be visible yet; 408, 409 (key in flight), 425 and 429 are transient. 401 and 403 are a token rotation or a
            // missing scope that an operator fixes, so the row waits and retries rather than losing audit evidence. Other 4xx will never succeed.
            if (status == 401 || status == 403 || status == 404 || status == 408 || status == 409 || status == 425 || status == 429) {
                throw new com.horus.bap.paymentprocess.application.port.out.DownstreamUnavailableException("payments answered " + status, e);
            }
            throw new Rejected("payments answered " + status);
        }
    }
}
