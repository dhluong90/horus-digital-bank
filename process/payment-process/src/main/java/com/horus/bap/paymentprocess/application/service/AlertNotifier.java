package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AlertDeadLetters;
import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import com.horus.bap.paymentprocess.application.port.out.DownstreamRejectedException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Tells the customer about an alert payments raised ({@code payments.alert.raised.v1}, #313, #314): a recall requested, a repair resolved,
 * a direct debit taken or refused, a direct debit ended, a repeating payment missed, a raised limit started, a Money Lock ended.
 * The tenant is the event's, never a request's. The message is the alert's own title and body (masked names, no more); the channel and
 * template of each kind come from configuration. The send carries the alert id as its idempotency key, so a redelivery that raced the
 * marker still sends once.
 *
 * <p>Failures are told apart. A transient one (the customer or notify service down, a 5xx, a timeout) is retried with the configured backoff and,
 * if the retries run out, parked in the dead letter as RETRIES_EXHAUSTED. A permanent one (malformed event, bad tenant, bad currency, a 4xx
 * refusal) is parked at once. Nothing is dropped silently, and no log line carries any payload text.
 */
public class AlertNotifier {

    public static final String ALERT_RAISED = "payments.alert.raised.v1";

    private static final Logger LOG = LoggerFactory.getLogger(AlertNotifier.class);

    public enum Result {
        IGNORED,
        SENT,
        DUPLICATE,
        NOT_ROUTED,
        /** Parked in the dead letter; see {@link AlertDeadLetters}. */
        PARKED
    }

    /** Waits between two tries of a transient failure. */
    public interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    static final Pattern TENANT = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final String UNKNOWN = "unknown";

    /**
     * What to do with one kind (or topic) of alert. With a {@code text}, that general text is all that leaves the bank: the alert's own words,
     * amount and payee stay in the app. Without one the alert's own title and body are sent.
     */
    public record Route(boolean enabled, String channel, String template, String text) {
        public Route(boolean enabled, String channel, String template) {
            this(enabled, channel, template, null);
        }

        boolean general() {
            return text != null && !text.isBlank();
        }
    }

    private final CustomerGateway customers;
    private final AlertNotices notices;
    private final ObjectMapper json;
    private final Map<String, Route> routes;
    private final AlertDeadLetters deadLetters;
    private final List<Duration> retryBackoffs;
    private final Sleeper sleeper;

    public AlertNotifier(CustomerGateway customers, AlertNotices notices, ObjectMapper json, Map<String, Route> routes,
                         AlertDeadLetters deadLetters, List<Duration> retryBackoffs, Sleeper sleeper) {
        this.customers = Objects.requireNonNull(customers);
        this.notices = Objects.requireNonNull(notices);
        this.json = Objects.requireNonNull(json);
        this.routes = Map.copyOf(routes);
        this.deadLetters = Objects.requireNonNull(deadLetters);
        this.retryBackoffs = List.copyOf(retryBackoffs);
        this.sleeper = Objects.requireNonNull(sleeper);
    }

    public Result handleMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            return Result.IGNORED;
        }
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (RuntimeException e) {
            // no event id is known and the exception text can echo the payload, so neither is logged
            return park(UNKNOWN, UNKNOWN, null, "MALFORMED");
        }
        if (!ALERT_RAISED.equals(event.path("type").asString(""))) {
            return Result.IGNORED;
        }
        String tenantRaw = event.path("tenantid").asString("");
        String eventRaw = event.path("id").asString("");
        String eventId = SAFE_ID.matcher(eventRaw).matches() ? eventRaw : UNKNOWN;
        if (!TENANT.matcher(tenantRaw).matches()) {
            return park(UNKNOWN, eventId, null, "BAD_TENANT");
        }
        String tenant = tenantRaw;
        JsonNode data = event.path("data");
        String alertId = data.path("alertId").asString("");
        String party = data.path("partyId").asString("");
        // The topic, when there is one, is the meaning; kind then only names the nearest older one (D-144).
        String topic = data.path("topic").asString("");
        String kind = topic.isBlank() ? data.path("kind").asString("") : topic;
        String body = data.path("body").asString("");
        if (eventRaw.isBlank() || alertId.isBlank() || party.isBlank() || kind.isBlank() || body.isBlank()) {
            return park(tenant, eventId, SAFE_ID.matcher(kind).matches() ? kind : null, "MISSING_FIELD");
        }
        Route route = routes.get(kind);
        if (route == null || !route.enabled()) {
            return Result.NOT_ROUTED;
        }
        if (notices.told(tenant, eventId)) {
            return Result.DUPLICATE;
        }
        String title = data.path("title").asString("");
        String message = route.general() ? route.text() : title.isBlank() ? body : title + ": " + body;
        Money amount = null;
        JsonNode m = data.path("amount");
        if (!route.general() && m.hasNonNull("currency") && m.hasNonNull("amountMinor")) {
            try {
                amount = Money.ofMinor(m.path("currency").asString(), m.path("amountMinor").asLong());
            } catch (IllegalArgumentException e) {
                return park(tenant, eventId, kind, "BAD_CURRENCY");
            }
        }
        String template = route.template() == null || route.template().isBlank() ? kind : route.template();
        var command = new AlertCommand(party, route.channel(), kind, template, message, amount,
                route.general() ? null : data.path("counterpartyNameMasked").asString(null), alertId);
        for (int attempt = 0;; attempt++) {
            try {
                customers.sendAlert(tenant, "alert-" + alertId, command);
                break;
            } catch (DownstreamRejectedException e) {
                return park(tenant, eventId, kind, "REJECTED");
            } catch (RuntimeException e) {
                if (attempt >= retryBackoffs.size()) {
                    return park(tenant, eventId, kind, "RETRIES_EXHAUSTED");
                }
                deadLetters.retried();
                LOG.warn("alert send failed, retry {}/{}: id={} tenant={} cause={}", attempt + 1, retryBackoffs.size(), eventId, tenant,
                        e.getClass().getSimpleName());
                try {
                    sleeper.sleep(retryBackoffs.get(attempt));
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    // not told and not marked: park so the event is not lost with the interrupted thread
                    return park(tenant, eventId, kind, "RETRIES_EXHAUSTED");
                }
            }
        }
        notices.markTold(tenant, eventId, alertId, kind);
        return Result.SENT;
    }

    private Result park(String tenant, String eventId, String kind, String reason) {
        deadLetters.park(tenant, eventId, kind, reason);
        return Result.PARKED;
    }
}
