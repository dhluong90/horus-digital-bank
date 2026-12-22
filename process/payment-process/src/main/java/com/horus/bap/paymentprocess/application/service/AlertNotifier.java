package com.horus.bap.paymentprocess.application.service;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway;
import com.horus.bap.paymentprocess.application.port.out.CustomerGateway.AlertCommand;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Tells the customer about an alert payments raised ({@code payments.alert.raised.v1}, #313, #314): a recall requested, a repair resolved,
 * a direct debit taken or refused, a direct debit ended. Those kinds are not on the customer's alert list, so this is the only way they hear.
 * The tenant is the event's, never a request's. The message is the alert's own title and body (masked names, no more); the channel and
 * template of each kind come from configuration. The send carries the alert id as its idempotency key, so a redelivery that raced the
 * marker still sends once.
 */
public class AlertNotifier {

    public static final String ALERT_RAISED = "payments.alert.raised.v1";

    private static final Logger LOG = LoggerFactory.getLogger(AlertNotifier.class);

    public enum Result {
        IGNORED,
        SENT,
        DUPLICATE,
        NOT_ROUTED
    }

    /** What to do with one kind of alert. */
    public record Route(boolean enabled, String channel, String template) {
    }

    private final CustomerGateway customers;
    private final AlertNotices notices;
    private final ObjectMapper json;
    private final Map<String, Route> routes;

    public AlertNotifier(CustomerGateway customers, AlertNotices notices, ObjectMapper json, Map<String, Route> routes) {
        this.customers = Objects.requireNonNull(customers);
        this.notices = Objects.requireNonNull(notices);
        this.json = Objects.requireNonNull(json);
        this.routes = Map.copyOf(routes);
    }

    /** @throws RuntimeException when the send failed and the event should be delivered again */
    public Result handleMessage(String payload) {
        if (payload == null || payload.isBlank()) {
            return Result.IGNORED;
        }
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (RuntimeException e) {
            LOG.warn("dropping malformed alert event: {}", e.toString());
            return Result.IGNORED;
        }
        if (!ALERT_RAISED.equals(event.path("type").asString(""))) {
            return Result.IGNORED;
        }
        String tenant = event.path("tenantid").asString("");
        String eventId = event.path("id").asString("");
        JsonNode data = event.path("data");
        String alertId = data.path("alertId").asString("");
        String party = data.path("partyId").asString("");
        String kind = data.path("kind").asString("");
        String body = data.path("body").asString("");
        if (tenant.isBlank() || eventId.isBlank() || alertId.isBlank() || party.isBlank() || kind.isBlank() || body.isBlank()) {
            LOG.warn("dropping alert event id={} because tenant, id, alert, party, kind or body is missing", eventId);
            return Result.IGNORED;
        }
        Route route = routes.get(kind);
        if (route == null || !route.enabled()) {
            return Result.NOT_ROUTED;
        }
        if (notices.told(tenant, eventId)) {
            return Result.DUPLICATE;
        }
        String title = data.path("title").asString("");
        String message = title.isBlank() ? body : title + ": " + body;
        Money amount = null;
        JsonNode m = data.path("amount");
        if (m.hasNonNull("currency") && m.hasNonNull("amountMinor")) {
            amount = Money.ofMinor(m.path("currency").asString(), m.path("amountMinor").asLong());
        }
        String template = route.template() == null || route.template().isBlank() ? kind : route.template();
        customers.sendAlert(tenant, "alert-" + alertId, new AlertCommand(party, route.channel(), kind, template, message, amount,
                data.path("counterpartyNameMasked").asString(null), alertId));
        notices.markTold(tenant, eventId, alertId, kind);
        return Result.SENT;
    }
}
