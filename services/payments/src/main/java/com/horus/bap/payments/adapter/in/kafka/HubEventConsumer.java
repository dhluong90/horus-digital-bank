package com.horus.bap.payments.adapter.in.kafka;

import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.domain.model.v2.HubStatus;
import com.horus.bap.payments.domain.model.v2.HubUpdate;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Consumes {@code payment-hub-acl.events.v1} (libs/adapter-sdk/api/events/payment-hub-acl.yaml). Each
 * {@code payment-hub.payment.*} event is applied once through the inbox and ranked by the order (ADR-0008). The tenant is
 * the event's own, set by the ACL from its caller's token; the topic is internal to the bank.
 */
public class HubEventConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(HubEventConsumer.class);
    private static final String PREFIX = "payment-hub.payment.";

    private final OrderV2UseCase orders;
    private final ObjectMapper json;

    public HubEventConsumer(OrderV2UseCase orders, ObjectMapper json) {
        this.orders = orders;
        this.json = json;
    }

    @KafkaListener(topics = "${payments.v2.hub-events.topic:payment-hub-acl.events.v1}",
            groupId = "${payments.v2.hub-events.group-id:payments}",
            properties = {"allow.auto.create.topics=false", "auto.offset.reset=earliest"})
    public void onMessage(String payload) {
        handle(payload);
    }

    /** @return true when the event changed an order */
    public boolean handle(String payload) {
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (RuntimeException e) {
            LOG.warn("dropping a hub event that is not JSON: {}", e.toString());
            return false;
        }
        String type = event.path("type").asString("");
        if (!type.startsWith(PREFIX)) {
            return false;
        }
        JsonNode d = event.path("data");
        String tenant = event.path("tenantid").asString("");
        String id = event.path("id").asString("");
        String paymentId = d.path("paymentId").asString("");
        HubStatus status;
        try {
            status = HubStatus.valueOf(d.path("hubStatus").asString(""));
        } catch (IllegalArgumentException e) {
            LOG.warn("dropping hub event {} with unknown status {}", id, d.path("hubStatus"));
            return false;
        }
        if (tenant.isBlank() || id.isBlank() || paymentId.isBlank()) {
            LOG.warn("dropping hub event {} without tenant, id or paymentId", type);
            return false;
        }
        HubUpdate u = new HubUpdate(status, text(d, "hubReference"), text(d, "reasonCode"), text(d, "isoReasonCode"),
                d.hasNonNull("statusAt") ? Instant.parse(d.get("statusAt").asString()) : null,
                d.hasNonNull("hubSequence") ? d.get("hubSequence").asLong() : null,
                d.hasNonNull("holdConsumedByHub") ? d.get("holdConsumedByHub").asBoolean() : null);
        String correlationId = event.path("correlationid").asString(id);
        return orders.applyHubEvent(tenant, id, type, paymentId, u, correlationId);
    }

    private static String text(JsonNode d, String field) {
        JsonNode v = d.get(field);
        return v == null || v.isNull() || v.asString().isBlank() ? null : v.asString();
    }
}
