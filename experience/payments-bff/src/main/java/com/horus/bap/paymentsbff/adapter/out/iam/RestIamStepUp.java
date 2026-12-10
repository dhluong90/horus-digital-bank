package com.horus.bap.paymentsbff.adapter.out.iam;

import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentsbff.application.port.out.StepUpGateway;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.ObjectMapper;

/** Calls iam with this service's token and the customer in the on-behalf headers; iam's codes pass through, no retry (T-08). */
public class RestIamStepUp implements StepUpGateway {

    private final RestClient client;
    private final ObjectMapper json;
    private final ServiceTokenProvider tokens;

    public RestIamStepUp(RestClient client, ObjectMapper json, ServiceTokenProvider tokens) {
        this.client = client;
        this.json = json;
        this.tokens = tokens;
    }

    record Amount(String currency, Long amountMinor) {
    }

    record DisplayBody(Amount amount, String payee) {
    }

    record ChallengeBody(String action, String method, Map<String, String> binding, DisplayBody display) {
    }

    record VerifyBody(String proof) {
    }

    @Override
    public Issued challenge(String tenantId, String customerId, String idempotencyKey, String action, String method, Map<String, String> binding,
                            Display display) {
        DisplayBody shown = display == null || (display.currency() == null && display.payee() == null) ? null
                : new DisplayBody(display.currency() == null ? null : new Amount(display.currency(), display.amountMinor()), display.payee());
        try {
            ResponseEntity<Challenge> r = client.post().uri("/api/v1/step-ups").headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).body(new ChallengeBody(action, method, binding, shown))
                    .retrieve().toEntity(Challenge.class);
            return new Issued(r.getBody(), "true".equals(r.getHeaders().getFirst("Idempotency-Replayed")));
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("iam unreachable", e);
        }
    }

    @Override
    public Verified verify(String tenantId, String customerId, String idempotencyKey, String challengeId, String proof) {
        try {
            return client.post().uri("/api/v1/step-ups/{id}/verify", challengeId).headers(h -> tokens.apply(h, tenantId, customerId))
                    .header("Idempotency-Key", idempotencyKey).body(new VerifyBody(proof)).retrieve().body(Verified.class);
        } catch (RestClientResponseException e) {
            throw refused(e);
        } catch (ResourceAccessException e) {
            throw new Unavailable("iam unreachable", e);
        }
    }

    private RuntimeException refused(RestClientResponseException e) {
        int status = e.getStatusCode().value();
        if (e.getStatusCode().is5xxServerError() || status == 401 || status == 403) {
            // A refused service token is our fault, not the customer's.
            return new Unavailable("iam answered " + status, e);
        }
        String code = "SERVICE_UNAVAILABLE";
        String detail = "Step-up is not available right now.";
        try {
            Map<?, ?> problem = json.readValue(e.getResponseBodyAsByteArray(), Map.class);
            if (problem.get("code") != null) {
                code = String.valueOf(problem.get("code"));
            }
            if (problem.get("detail") != null) {
                detail = String.valueOf(problem.get("detail"));
            }
        } catch (RuntimeException ignored) {
            return new Unavailable("iam answered " + status + " without a problem body", e);
        }
        return new Refused(status, code, detail);
    }
}
