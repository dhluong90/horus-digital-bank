package com.horus.bap.payments.adapter.in.kafka;

import com.horus.bap.commons.money.Money;
import com.horus.bap.payments.application.port.in.MandateNoticeUseCase;
import com.horus.bap.payments.domain.model.Mandate;
import com.horus.bap.payments.domain.model.MandateDebit;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Consumes the mandate and debit events of {@code payment-hub-acl.events.v1} (libs/adapter-sdk/api/events/payment-hub-acl.yaml
 * 1.2.0). It has its own consumer group, so it sees every event next to the order consumer. Each event is applied once through the
 * inbox. An unknown {@code change} is not an error: only the status and who made the change matter here.
 */
public class MandateEventConsumer {

    private static final Logger LOG = LoggerFactory.getLogger(MandateEventConsumer.class);
    static final String REQUESTED = "payment-hub.mandate.requested.v1";
    static final String CHANGED = "payment-hub.mandate.changed.v1";
    static final String DEBIT = "payment-hub.debit.advised.v1";

    private final MandateNoticeUseCase notices;
    private final ObjectMapper json;

    public MandateEventConsumer(MandateNoticeUseCase notices, ObjectMapper json) {
        this.notices = notices;
        this.json = json;
    }

    @KafkaListener(topics = "${payments.v2.hub-events.topic:payment-hub-acl.events.v1}",
            groupId = "${payments.mandates.group-id:payments-mandates}",
            properties = {"allow.auto.create.topics=false", "auto.offset.reset=earliest"})
    public void onMessage(String payload) {
        handle(payload);
    }

    /** @return true when the event was applied (false for a duplicate, another type or an event that cannot be read) */
    public boolean handle(String payload) {
        JsonNode event;
        try {
            event = json.readTree(payload);
        } catch (RuntimeException e) {
            LOG.warn("dropping a hub event that is not JSON: {}", e.toString());
            return false;
        }
        String type = event.path("type").asString("");
        if (!REQUESTED.equals(type) && !CHANGED.equals(type) && !DEBIT.equals(type)) {
            return false;
        }
        String tenant = event.path("tenantid").asString("");
        String id = event.path("id").asString("");
        JsonNode d = event.path("data");
        if (tenant.isBlank() || id.isBlank() || !d.hasNonNull("mandateId")) {
            LOG.warn("dropping hub event {} without tenant, id or mandateId", type);
            return false;
        }
        try {
            return switch (type) {
                case REQUESTED -> notices.requested(tenant, id, mandate(d, Mandate.Status.PENDING_APPROVAL));
                case CHANGED -> notices.changed(tenant, id, mandate(d, Mandate.Status.valueOf(d.path("status").asString(""))),
                        d.path("change").asString(""), d.path("changedBy").asString(""));
                default -> notices.debitAdvised(id, new MandateDebit(tenant, d.path("debitId").asString(), d.get("mandateId").asString(),
                        d.path("customerId").asString(), money(d.get("amount")), d.path("outcome").asString(), text(d, "reasonCode"),
                        d.path("disputeClaim").asBoolean(false), Instant.parse(d.path("advisedAt").asString())));
            };
        } catch (RuntimeException e) {
            LOG.warn("dropping hub event {} ({}) that cannot be read: {}", id, type, e.toString());
            return false;
        }
    }

    private static Mandate mandate(JsonNode d, Mandate.Status status) {
        return new Mandate(d.get("mandateId").asString(), d.path("version").asLong(1), status, d.path("customerId").asString(),
                d.path("accountId").asString(), text(d, "billerId"), text(d, "billerName"), null,
                d.hasNonNull("requestedLimit") ? money(d.get("requestedLimit")) : null,
                d.hasNonNull("perDebitLimit") ? money(d.get("perDebitLimit")) : null,
                instant(d, "requestedAt"), instant(d, "requestExpiresAt"), instant(d, "changedAt"), null, d.path("suspended").asBoolean(false));
    }

    private static Money money(JsonNode m) {
        return Money.ofMinor(m.get("currency").asString(), m.get("amountMinor").asLong());
    }

    private static Instant instant(JsonNode d, String field) {
        return d.hasNonNull(field) ? Instant.parse(d.get(field).asString()) : null;
    }

    private static String text(JsonNode d, String field) {
        return d.hasNonNull(field) && !d.get(field).asString().isBlank() ? d.get(field).asString() : null;
    }
}
