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
 * catches on {@code uetr}, and {@code payments.order.settled.v2} and {@code payments.order.failed.v2} on {@code paymentId}
 * (the hub wait of {@code pay-hub-submit-v1}, #274). Retries up to 3 times over the configured backoff budget before
 * logging and dropping (W98); the hub wait does not depend on the message, its tick reads the order. {@code payments.order.screened.v2}
 * and {@code payments.order.blocked.v2} wake a payment held for a check (#674); they are tried once, because its beat reads the order too.
 */
public class OrderEventCorrelator {

    public static final String ACCEPTED_EVENT_TYPE = "payments.order.accepted.v1";
    public static final String REJECTED_EVENT_TYPE = "payments.order.rejected.v1";
    public static final String SETTLED_V2_EVENT_TYPE = "payments.order.settled.v2";
    public static final String FAILED_V2_EVENT_TYPE = "payments.order.failed.v2";
    /** A scheduled order came due (SCHEDULED to INITIATED), or its customer cancelled it before the day (#311). */
    public static final String ACTIVATED_V2_EVENT_TYPE = "payments.order.activated.v2";
    public static final String CANCELLED_V2_EVENT_TYPE = "payments.order.cancelled.v2";
    /** A held order was let go, or an order was blocked: with or without a hold before it (#674). */
    public static final String SCREENED_V2_EVENT_TYPE = "payments.order.screened.v2";
    public static final String BLOCKED_V2_EVENT_TYPE = "payments.order.blocked.v2";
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
        boolean v2 = SETTLED_V2_EVENT_TYPE.equals(eventType) || FAILED_V2_EVENT_TYPE.equals(eventType)
                || ACTIVATED_V2_EVENT_TYPE.equals(eventType) || CANCELLED_V2_EVENT_TYPE.equals(eventType);
        boolean decision = SCREENED_V2_EVENT_TYPE.equals(eventType) || BLOCKED_V2_EVENT_TYPE.equals(eventType);
        if (!v2 && !decision && !ACCEPTED_EVENT_TYPE.equals(eventType) && !REJECTED_EVENT_TYPE.equals(eventType)) {
            return Result.IGNORED;
        }

        JsonNode data = event.path("data");
        String eventId = event.path("id").asString("");
        String tenantId = event.path("tenantid").asString("");
        String correlationKey;
        Map<String, Object> variables;
        if (v2 || decision) {
            correlationKey = data.path("paymentId").asString("");
            if (correlationKey.isBlank()) {
                LOG.warn("dropping {} event id={} tenant={} because paymentId is missing", eventType, eventId, tenantId);
                return Result.DROPPED;
            }
            variables = decision ? Map.of("paymentId", correlationKey) : buildV2Variables(eventType, correlationKey, data);
        } else {
            correlationKey = firstNonBlank(event.path("uetr").asString(""), data.path("uetr").asString(""));
            if (correlationKey.isBlank()) {
                LOG.warn("dropping {} event id={} tenant={} because uetr is missing", eventType, eventId, tenantId);
                return Result.DROPPED;
            }
            variables = buildVariables(eventType, correlationKey, data);
        }
        String idempotencyKey = eventId.isBlank() ? eventType + ":" + correlationKey : eventId;

        if (decision) {
            // No waiting catch is normal here: an order blocked without a hold has none, and the state is read again on the beat.
            return correlator.correlate(tenantId, eventType, correlationKey, variables, idempotencyKey) == CorrelationOutcome.DELIVERED
                    ? Result.CORRELATED : Result.IGNORED;
        }

        int maxAttempts = 1 + retryBackoffs.size();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            CorrelationOutcome outcome = correlator.correlate(tenantId, eventType, correlationKey, variables, idempotencyKey);
            if (outcome == CorrelationOutcome.DELIVERED) {
                LOG.debug("correlated {} event id={} key={} on attempt {}/{}",
                        eventType, eventId, correlationKey, attempt, maxAttempts);
                return Result.CORRELATED;
            }
            if (attempt <= retryBackoffs.size()) {
                Duration delay = retryBackoffs.get(attempt - 1);
                LOG.debug("no waiting catch for {} event id={} key={} (attempt {}/{}); retrying in {} ms",
                        eventType, eventId, correlationKey, attempt, maxAttempts, delay.toMillis());
                try {
                    sleeper.sleep(delay);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    LOG.warn("interrupted while retrying {} event id={} key={}; dropping message",
                            eventType, eventId, correlationKey);
                    return Result.DROPPED;
                }
            }
        }

        LOG.warn("dropping {} event id={} tenant={} key={} after {} retries found no waiting catch",
                eventType, eventId, tenantId, correlationKey, retryBackoffs.size());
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

    /** Every variable the catches map is always present, so an output mapping never reads a missing one. */
    private static Map<String, Object> buildV2Variables(String eventType, String paymentId, JsonNode data) {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("paymentId", paymentId);
        if (ACTIVATED_V2_EVENT_TYPE.equals(eventType) || CANCELLED_V2_EVENT_TYPE.equals(eventType)) {
            vars.put("status", ACTIVATED_V2_EVENT_TYPE.equals(eventType) ? "ACTIVATED" : "CANCELLED");
            return vars;
        }
        vars.put("status", SETTLED_V2_EVENT_TYPE.equals(eventType) ? "SETTLED" : "FAILED");
        String iso = data.path("isoReasonCode").asString("");
        vars.put("reasonCode", HubRefusalReason.of(data.path("reasonCode").asString(""), iso));
        vars.put("isoReasonCode", iso);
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
