package com.horus.bap.paymentsbff.adapter.in.kafka;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the order events of the payments service and hands the finished ones to the listeners of the customer they belong to.
 * Each instance has its own consumer group and starts at the latest offset: the stream is live push, not a replay.
 */
public class PaymentEventListener {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentEventListener.class);

    private final ObjectMapper json;
    private final PaymentUpdates updates;

    public PaymentEventListener(ObjectMapper json, PaymentUpdates updates) {
        this.json = json;
        this.updates = updates;
    }

    @KafkaListener(topics = "${payments-bff.events.topic:payments.events.v1}",
            groupId = "payments-bff-#{T(java.util.UUID).randomUUID().toString()}",
            properties = {"auto.offset.reset=latest", "allow.auto.create.topics=false"})
    public void onEvent(String message) {
        try {
            JsonNode event = json.readTree(message);
            JsonNode data = event.path("data");
            State state = switch (data.path("status").asString("")) {
                case "COMPLETED" -> State.COMPLETED;
                case "REJECTED" -> State.REJECTED;
                case "PENDING_AUTH" -> State.PENDING_AUTH;
                default -> null;
            };
            String tenant = event.path("tenantid").asString("");
            String party = data.path("partyId").asString("");
            if (state == null || tenant.isEmpty() || party.isEmpty()) {
                return;
            }
            // The v1 events carry instructedAmount, the v2 order events amount.
            JsonNode amount = data.hasNonNull("instructedAmount") ? data.path("instructedAmount") : data.path("amount");
            Instant time = event.hasNonNull("time") ? Instant.parse(event.get("time").asString()) : Instant.now();
            PaymentStatus status = new PaymentStatus(data.path("paymentId").asString(), state,
                    "SG_FAST_ACCOUNT".equals(data.path("paymentType").asString("")) ? "SG_FAST_ACCOUNT" : "OWN_TRANSFER",
                    data.path("debtorAccountId").asString(null), data.path("creditorAccountId").asString(null),
                    Money.ofMinor(amount.path("currency").asString(), amount.path("amountMinor").asLong()), null,
                    data.path("reasonCode").asString(null), data.path("reasonMessage").asString(null), null, null, time);
            updates.publish(tenant, party, status);
        } catch (RuntimeException e) {
            // The class name only: a parser message can quote a fragment of the payload.
            LOG.warn("ignoring an event that could not be read: {}", e.getClass().getSimpleName());
        }
    }
}
