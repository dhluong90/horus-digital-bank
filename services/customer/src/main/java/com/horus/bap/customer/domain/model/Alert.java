package com.horus.bap.customer.domain.model;

import com.horus.bap.commons.money.Money;
import java.time.Instant;
import java.util.Set;

/** Customer alert or receipt sent through the notification adapter (W51). */
public record Alert(String tenantId, String alertId, String partyId, String channel, String event,
                    String template, String message, Money amount, String payeeNameMasked, String reference,
                    Status status, String providerNotificationId, Instant sentAt) {

    public enum Status { SENT, FAILED }

    private static final Set<String> CHANNELS = Set.of("PUSH", "EMAIL", "SMS", "PUSH_AND_EMAIL");

    public Alert {
        if (tenantId == null || tenantId.isBlank()) {
            throw new IllegalArgumentException("tenantId must not be blank");
        }
        if (alertId == null || alertId.isBlank()) {
            throw new IllegalArgumentException("alertId must not be blank");
        }
        if (partyId == null || partyId.isBlank()) {
            throw new IllegalArgumentException("partyId must not be blank");
        }
        if (channel == null || !CHANNELS.contains(channel)) {
            throw new IllegalArgumentException("unsupported notification channel: " + channel);
        }
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("message must not be blank");
        }
    }
}
