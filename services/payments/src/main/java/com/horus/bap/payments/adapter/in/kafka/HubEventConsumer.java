package com.horus.bap.payments.adapter.in.kafka;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.HubAdvices;
import com.horus.bap.payments.application.port.in.OrderV2UseCase;
import com.horus.bap.payments.application.port.in.OverseasTrackingUseCase;
import com.horus.bap.payments.domain.model.v2.TrackingStep;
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

    private static final String TRACKED = "payment-hub.payment.tracked.v1";
    private static final String CREDIT = "payment-hub.credit.received.v1";
    private static final String RECALL_ANSWER = "payment-hub.recall.answered.v1";

    private final OrderV2UseCase orders;
    private final HubAdvices advices;
    private final ObjectMapper json;
    private final OverseasTrackingUseCase tracking;

    public HubEventConsumer(OrderV2UseCase orders, ObjectMapper json) {
        this(orders, null, json);
    }

    /** With the advices of M4: inbound credits (#321) and recall answers (#319). */
    public HubEventConsumer(OrderV2UseCase orders, HubAdvices advices, ObjectMapper json) {
        this(orders, advices, null, json);
    }

    /** With the tracking of overseas payments (M6, #336). */
    public HubEventConsumer(OrderV2UseCase orders, HubAdvices advices, OverseasTrackingUseCase tracking, ObjectMapper json) {
        this.orders = orders;
        this.advices = advices;
        this.tracking = tracking;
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
        if (advices != null && (CREDIT.equals(type) || RECALL_ANSWER.equals(type))) {
            return advice(type, event);
        }
        if (TRACKED.equals(type)) {
            return tracked(event);
        }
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
                d.hasNonNull("holdConsumedByHub") ? d.get("holdConsumedByHub").asBoolean() : null, text(d, "returnReference"),
                text(d, "recallId"));
        String correlationId = event.path("correlationid").asString(id);
        return orders.applyHubEvent(tenant, id, type, paymentId, u, correlationId);
    }

    /** A tracking step changes no status; it is recorded once and shown to the customer. An unknown word is kept as the neutral step. */
    private boolean tracked(JsonNode event) {
        if (tracking == null) {
            return false;
        }
        JsonNode d = event.path("data");
        String tenant = event.path("tenantid").asString("");
        String id = event.path("id").asString("");
        String paymentId = d.path("paymentId").asString("");
        if (tenant.isBlank() || id.isBlank() || paymentId.isBlank() || !d.hasNonNull("step") || !d.hasNonNull("sequence")) {
            LOG.warn("dropping a tracking event {} without tenant, id, paymentId, step or sequence", id);
            return false;
        }
        Instant at;
        try {
            at = d.hasNonNull("trackedAt") ? Instant.parse(d.get("trackedAt").asString()) : null;
        } catch (RuntimeException e) {
            LOG.warn("dropping tracking event {} with a trackedAt that is not a time", id);
            return false;
        }
        JsonNode agent = d.path("agent");
        return tracking.onStep(tenant, id, paymentId, new TrackingStep(d.get("step").asString(), d.get("sequence").asInt(),
                text(agent, "bic"), text(agent, "name"), at, text(d, "hubMessageId")), event.path("correlationid").asString(id));
    }

    private boolean advice(String type, JsonNode event) {
        JsonNode d = event.path("data");
        String tenant = event.path("tenantid").asString("");
        String id = event.path("id").asString("");
        String correlationId = event.path("correlationid").asString(id);
        if (tenant.isBlank() || id.isBlank()) {
            LOG.warn("dropping {} without tenant or id", type);
            return false;
        }
        try {
            if (CREDIT.equals(type)) {
                JsonNode a = d.path("amount");
                if (!a.hasNonNull("currency") || !a.hasNonNull("amountMinor") || a.get("amountMinor").asLong() <= 0
                        || d.path("accountId").asString("").isBlank()) {
                    LOG.warn("dropping credit advice {} without an account or a positive amount", id);
                    return false;
                }
                return advices.onCredit(new HubAdvices.Credit(tenant, id, d.get("accountId").asString(),
                        Money.ofMinor(a.get("currency").asString(), a.get("amountMinor").asLong()), text(d, "hubReference"),
                        text(d, "hubMessageId"), text(d, "counterpartyNameMasked"),
                        d.hasNonNull("bookedAt") ? Instant.parse(d.get("bookedAt").asString()) : null, correlationId));
            }
            String answer = d.path("answer").asString("");
            if (!"ACCEPTED".equals(answer) && !"REJECTED".equals(answer)) {
                LOG.warn("dropping recall answer {} with answer {}", id, answer);
                return false;
            }
            return advices.onRecallAnswer(tenant, id, d.path("paymentId").asString(""), text(d, "recallId"), "ACCEPTED".equals(answer),
                    text(d, "reasonCode"), d.hasNonNull("answeredAt") ? Instant.parse(d.get("answeredAt").asString()) : null,
                    correlationId);
        } catch (RuntimeException e) {
            if (e instanceof com.horus.bap.payments.application.port.out.CoreAccounts.CoreUnavailable) {
                throw e; // the listener retries: the core may answer next time
            }
            LOG.warn("dropping {} {} that could not be read: {}", type, id, e.getClass().getSimpleName());
            return false;
        }
    }

    private static String text(JsonNode d, String field) {
        JsonNode v = d.get(field);
        return v == null || v.isNull() || v.asString().isBlank() ? null : v.asString();
    }
}
