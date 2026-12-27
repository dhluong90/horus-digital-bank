package com.horus.bap.paymentsbff.adapter.in.kafka;

import com.horus.bap.commons.money.Money;
import com.horus.bap.paymentsbff.application.port.in.PaymentUpdates;
import com.horus.bap.paymentsbff.application.port.out.PaymentProcess;
import com.horus.bap.paymentsbff.domain.model.CustomerState;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus;
import com.horus.bap.paymentsbff.domain.model.PaymentStatus.State;
import com.horus.bap.paymentsbff.domain.model.PaymentTypes;
import com.horus.bap.paymentsbff.domain.model.RefusalWording;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the order events of the payments service and hands the news to the listeners of the customer it belongs to: a payment that waits
 * for the customer or ended, and a new tracking step of an overseas payment (#659).
 * Each instance has its own consumer group and starts at the latest offset: the stream is live push, not a replay.
 */
public class PaymentEventListener {

    private static final Logger LOG = LoggerFactory.getLogger(PaymentEventListener.class);
    private static final String TRACKED = "payments.order.tracked.v1";
    /** Memory bound only: how many of the latest payments not sent are remembered, so that each one is told once. */
    private static final int REMEMBERED = 10_000;

    private final ObjectMapper json;
    private final PaymentUpdates updates;
    private final PaymentProcess process;
    private final PaymentTypes types;
    private final Set<String> toldNotSent = Collections.synchronizedSet(Collections.newSetFromMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
            return size() > REMEMBERED;
        }
    }));

    public PaymentEventListener(ObjectMapper json, PaymentUpdates updates, PaymentProcess process, PaymentTypes types) {
        this.json = json;
        this.updates = updates;
        this.process = process;
        this.types = types;
    }

    @KafkaListener(topics = "${payments-bff.events.topic:payments.events.v1}",
            groupId = "payments-bff-#{T(java.util.UUID).randomUUID().toString()}",
            properties = {"auto.offset.reset=latest", "allow.auto.create.topics=false"})
    public void onEvent(String message) {
        try {
            JsonNode event = json.readTree(message);
            JsonNode data = event.path("data");
            String tenant = event.path("tenantid").asString("");
            String party = data.path("partyId").asString("");
            if (tenant.isEmpty() || party.isEmpty()) {
                return;
            }
            String paymentId = data.path("paymentId").asString();
            if (TRACKED.equals(event.path("type").asString(""))) {
                updates.publishTracking(tenant, party, paymentId);
                return;
            }
            State state = switch (CustomerState.of(data.path("status").asString(""))) {
                case "COMPLETED" -> State.COMPLETED;
                case "REJECTED" -> State.REJECTED;
                case "PENDING_AUTH" -> State.PENDING_AUTH;
                default -> null;
            };
            boolean notSent = state == State.REJECTED;
            // Payments publishes one to three events for a payment not sent, with different fields: the customer gets one update, always alike (#661).
            if (state == null || notSent && !toldNotSent.add(tenant + "/" + paymentId)) {
                return;
            }
            // The v1 events carry instructedAmount, the v2 order events amount.
            JsonNode amount = data.hasNonNull("instructedAmount") ? data.path("instructedAmount") : data.path("amount");
            Instant time = event.hasNonNull("time") ? Instant.parse(event.get("time").asString()) : Instant.now();
            String paymentType = data.path("paymentType").asString(PaymentTypes.INTERNAL);
            updates.publish(tenant, party, new PaymentStatus(paymentId, state, channelType(tenant, party, paymentId, paymentType),
                    data.path("debtorAccountId").asString(null), notSent ? null : data.path("creditorAccountId").asString(null),
                    Money.ofMinor(amount.path("currency").asString(), amount.path("amountMinor").asLong()), null,
                    data.path("reasonCode").asString(notSent ? RefusalWording.DECLINED : null), data.path("reasonMessage").asString(null), null, null, time,
                    null, null, null, null, null, null, types.configuredType(paymentType)));
        } catch (RuntimeException e) {
            // The class name only: a parser message can quote a fragment of the payload.
            LOG.warn("ignoring an event that could not be read: {}", e.getClass().getSimpleName());
        }
    }

    private String channelType(String tenant, String party, String paymentId, String paymentType) {
        return types.channelType(paymentType, PaymentTypes.PROXY.equals(paymentType) && isScannedQr(tenant, party, paymentId),
                PaymentTypes.staysAtThisBank(paymentType));
    }

    /** An event does not say whether a PayNow payment came from a scanned QR; the payment does. It is read only for a customer who is listening. */
    private boolean isScannedQr(String tenant, String party, String paymentId) {
        if (!updates.isListening(tenant, party)) {
            return false;
        }
        try {
            return process.find(tenant, party, paymentId).filter(p -> PaymentTypes.SGQR.equals(p.type())).isPresent();
        } catch (RuntimeException e) {
            LOG.debug("sending an update without the QR detail: {}", e.getClass().getSimpleName());
            return false;
        }
    }
}
