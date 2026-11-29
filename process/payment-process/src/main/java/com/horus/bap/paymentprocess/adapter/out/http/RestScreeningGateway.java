package com.horus.bap.paymentprocess.adapter.out.http;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.horus.bap.commons.web.ServiceTokenProvider;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.MoneyDto;
import com.horus.bap.paymentprocess.adapter.out.http.HttpSupport.Problem;
import com.horus.bap.paymentprocess.application.port.out.ScreeningPort;
import java.time.Instant;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * REST adapter for {@link ScreeningPort} calling {@code POST /screening/v1/screen} on the screening adapter or mock.
 * Converts 5xx responses, connection failures, and read timeouts into deterministic {@link ScreeningStatus#ERROR}.
 */
public class RestScreeningGateway implements ScreeningPort {

    private static final Logger LOG = LoggerFactory.getLogger(RestScreeningGateway.class);

    private final RestClient http;
    private final ServiceTokenProvider tokens;

    public RestScreeningGateway(RestClient.Builder builder, DownstreamProperties props, ServiceTokenProvider tokens) {
        this.http = HttpSupport.client(builder, props.screeningUrl(), props);
        this.tokens = tokens;
    }

    @Override
    public ScreeningDecision screen(String tenantId, String idempotencyKey, ScreeningRequest request) {
        Objects.requireNonNull(request, "screening request must not be null");
        String key = (idempotencyKey == null || idempotencyKey.isBlank()) ? HttpSupport.correlation() : idempotencyKey;
        ScreenBody body = new ScreenBody(
                request.partyId(),
                request.direction().name(),
                request.counterpartyName(),
                request.countryCode(),
                request.remittance(),
                MoneyDto.of(request.amount()));

        try {
            ScreenReply reply = http.post()
                    .uri("/screening/v1/screen")
                    .headers(h -> HttpSupport.headers(h, tokens, tenantId, null, key))
                    .body(body)
                    .retrieve()
                    .body(ScreenReply.class);
            if (reply == null || reply.status() == null) {
                LOG.warn("screening returned an empty payload for party={}", request.partyId());
                return ScreeningDecision.unavailable("Screening returned an empty response");
            }
            ScreeningStatus status = parseStatus(reply.status());
            if (status == ScreeningStatus.ERROR) {
                return new ScreeningDecision(
                        ScreeningStatus.ERROR,
                        reply.screeningRef(),
                        reply.matchedList(),
                        reply.score(),
                        reply.checkedAt(),
                        "SCREENING_UNAVAILABLE",
                        "Unrecognized screening status: " + reply.status());
            }
            return new ScreeningDecision(
                    status,
                    reply.screeningRef(),
                    reply.matchedList(),
                    reply.score(),
                    reply.checkedAt(),
                    null,
                    null);
        } catch (ResourceAccessException e) {
            LOG.warn("screening transport/timeout failure for party={}: {}", request.partyId(), e.toString());
            return ScreeningDecision.unavailable("Screening request timed out or failed: " + e.getMessage());
        } catch (RestClientResponseException e) {
            LOG.warn("screening HTTP error status={} for party={}: {}", e.getStatusCode().value(), request.partyId(), e.getMessage());
            Problem problem = parseProblem(e);
            String code = (e.getStatusCode().is5xxServerError() || problem == null || problem.code() == null)
                    ? "SCREENING_UNAVAILABLE"
                    : problem.code();
            String detail = problem != null && problem.detail() != null
                    ? problem.detail()
                    : "Screening service answered " + e.getStatusCode().value();
            return new ScreeningDecision(ScreeningStatus.ERROR, null, null, 0, null, code, detail);
        } catch (RestClientException e) {
            LOG.warn("screening client failure for party={}: {}", request.partyId(), e.toString());
            return ScreeningDecision.unavailable("Screening client failure: " + e.getMessage());
        }
    }

    private static ScreeningStatus parseStatus(String raw) {
        return switch (raw.toUpperCase()) {
            case "CLEAR" -> ScreeningStatus.CLEAR;
            case "POSSIBLE_HIT" -> ScreeningStatus.POSSIBLE_HIT;
            case "TRUE_HIT" -> ScreeningStatus.TRUE_HIT;
            default -> ScreeningStatus.ERROR;
        };
    }

    private static Problem parseProblem(RestClientResponseException e) {
        try {
            return e.getResponseBodyAs(Problem.class);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private record ScreenBody(
            String partyId,
            String direction,
            String counterpartyName,
            String countryCode,
            String remittance,
            MoneyDto amount) {
    }

    private record ScreenReply(
            String screeningRef,
            String status,
            String matchedList,
            int score,
            Instant checkedAt) {
    }
}
