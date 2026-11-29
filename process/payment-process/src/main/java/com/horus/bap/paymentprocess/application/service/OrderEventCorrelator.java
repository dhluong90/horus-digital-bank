package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator;
import com.horus.bap.paymentprocess.application.port.out.ProcessMessageCorrelator.CorrelationOutcome;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Correlates {@code payments.order.accepted.v1} and {@code payments.order.rejected.v1} CloudEvents to waiting process
 * catches on {@code uetr}, retrying up to 3 times over the configured backoff budget before logging and dropping (W98).
 */
public class OrderEventCorrelator {

    public static final String ACCEPTED_EVENT_TYPE = "payments.order.accepted.v1";
    public static final String REJECTED_EVENT_TYPE = "payments.order.rejected.v1";
    public static final List<Duration> DEFAULT_RETRY_BACKOFFS = List.of(
            Duration.ofMillis(500),
            Duration.ofMillis(1500),
            Duration.ofMillis(3000));

    private static final Logger LOG = LoggerFactory.getLogger(OrderEventCorrelator.class);

    public enum Result {
        IGNORED,
        CORRELATED,
        DROPPED
    }

    @FunctionalInterface
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private final ProcessMessageCorrelator correlator;
    private final ObjectMapper json;
    private final List<Duration> retryBackoffs;
    private final Sleeper sleeper;

    public OrderEventCorrelator(ProcessMessageCorrelator correlator, ObjectMapper json) {
        this(correlator, json, DEFAULT_RETRY_BACKOFFS, d -> Thread.sleep(d.toMillis()));
    }

    public OrderEventCorrelator(
            ProcessMessageCorrelator correlator,
            ObjectMapper json,
            List<Duration> retryBackoffs,
            Sleeper sleeper) {
        this.correlator = Objects.requireNonNull(correlator, "correlator must not be null");
        this.json = Objects.requireNonNull(json, "objectMapper must not be null");
        this.retryBackoffs = List.copyOf(Objects.requireNonNull(retryBackoffs, "retryBackoffs must not be null"));
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper must not be null");
    }

    public Result handleMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            return Result.IGNORED;
        }
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (RuntimeException e) {
            LOG.warn("dropping malformed order event payload: {}", e.toString());
            return Result.DROPPED;
        }

        String eventType = event.path("type").asString("");
        if (!ACCEPTED_EVENT_TYPE.equals(eventType) && !REJECTED_EVENT_TYPE.equals(eventType)) {
            return Result.IGNORED;
        }

        JsonNode data = event.path("data");
        String eventId = event.path("id").asString("");
        String tenantId = event.path("tenantid").asString("");
        String uetr = firstNonBlank(event.path("uetr").asString(""), data.path("uetr").asString(""));
        if (uetr.isBlank()) {
            LOG.warn("dropping {} event id={} tenant={} because uetr is missing", eventType, eventId, tenantId);
            return Result.DROPPED;
        }

        Map<String, Object> variables = buildVariables(eventType, uetr, data);
        String idempotencyKey = eventId.isBlank() ? eventType + ":" + uetr : eventId;

        int maxAttempts = 1 + retryBackoffs.size();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            CorrelationOutcome outcome = correlator.correlate(tenantId, eventType, uetr, variables, idempotencyKey);
            if (outcome == CorrelationOutcome.DELIVERED) {
                LOG.debug("correlated {} event id={} uetr={} on attempt {}/{}",
                        eventType, eventId, uetr, attempt, maxAttempts);
                return Result.CORRELATED;
            }
            if (attempt <= retryBackoffs.size()) {
                Duration delay = retryBackoffs.get(attempt - 1);
                LOG.debug("no waiting catch for {} event id={} uetr={} (attempt {}/{}); retrying in {} ms",
                        eventType, eventId, uetr, attempt, maxAttempts, delay.toMillis());
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    LOG.warn("interrupted while retrying {} event id={} uetr={}; dropping message",
                            eventType, eventId, uetr);
                    return Result.DROPPED;
                }
            }
        }

        LOG.warn("dropping {} event id={} tenant={} uetr={} after {} retries found no waiting catch",
                eventType, eventId, tenantId, uetr, retryBackoffs.size());
        return Result.DROPPED;
    }

    private static Map<String, Object> buildVariables(String eventType, String uetr, JsonNode data) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("uetr", uetr);
        vars.put("status", ACCEPTED_EVENT_TYPE.equals(eventType) ? "ACCEPTED" : "REJECTED");
        putIfPresent(vars, "paymentId", data, "paymentId");
        putIfPresent(vars, "reasonCode", data, "reasonCode");
        putIfPresent(vars, "reasonMessage", data, "reasonMessage");
        return vars;
    }

    private static void putIfPresent(Map<String, Object> target, String key, JsonNode data, String field) {
        String value = data.path(field).asString("");
        if (!value.isBlank()) {
            target.put(key, value);
        }
    }

    private static String firstNonBlank(String a, String b) {
        return !a.isBlank() ? a : b;
    }
}
