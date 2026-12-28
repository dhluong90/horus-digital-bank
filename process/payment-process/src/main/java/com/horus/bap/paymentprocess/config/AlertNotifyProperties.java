package com.horus.bap.paymentprocess.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How each kind of {@code payments.alert.raised.v1} reaches the customer. A kind is told on the channel and template set here; a kind with no
 * entry, or one switched off, is not sent (the customer still reads it from the alert list). A phone's lock screen and an email
 * are read by others too, so what is sent is the general {@code text} of the kind, without the amount and the payee; they are in the app.
 *
 * @param groupId the Kafka consumer group of the alert consumer
 * @param retryBackoffs waits between tries of a transient failure (customer or notify down, 5xx, timeout); when they run out the event is parked
 * @param kinds   per kind (CREDIT_RECEIVED, PAYMENT_RETURNED, RECALL_REQUESTED, REPAIR_RESOLVED, MANDATE_DEBIT, MANDATE_ENDED,
 *                PLAN_PAYMENT_MISSED, PLAN_PAYMENT_FAILED, LIMIT_RAISED, MONEY_LOCK_RELEASED, LIMIT_RAISE_REQUESTED,
 *                MONEY_LOCK_UNLOCK_REQUESTED, RECALL_REFUSED, MANDATE_REQUESTED, PLAN_STOPPED, PLAN_PAYMENT_SKIPPED,
 *                SCHEDULED_PAYMENT_CANCELLED, PLAN_NOT_SET_UP); the topic of an alert that has one
 */
@Validated
@ConfigurationProperties("payment-process.alert-notify")
public record AlertNotifyProperties(@NotBlank @DefaultValue("payment-process-alerts") String groupId,
                                    @DefaultValue({"500ms", "2s", "5s"}) java.util.List<java.time.Duration> retryBackoffs,
                                    Map<String, @Valid Route> kinds) {

    /** A stop, a skip and a cancel are always told (D-122): the customer may not be the one who did it. */
    private static final java.util.Set<String> ALWAYS_SENT = java.util.Set.of("PLAN_STOPPED", "PLAN_PAYMENT_SKIPPED", "SCHEDULED_PAYMENT_CANCELLED");

    public AlertNotifyProperties {
        retryBackoffs = retryBackoffs == null ? java.util.List.of() : java.util.List.copyOf(retryBackoffs);
        kinds = kinds == null ? Map.of() : Map.copyOf(kinds);
        kinds.forEach((kind, route) -> {
            if (!route.enabled() && ALWAYS_SENT.contains(kind)) {
                throw new IllegalArgumentException("alert-notify: " + kind + " cannot be switched off");
            }
        });
    }

    /**
     * @param enabled  whether this kind is sent to the customer; the service does not start when a stop, a skip or a cancel is switched off
     * @param channel  PUSH, EMAIL, SMS or PUSH_AND_EMAIL
     * @param template the template name the notification adapter renders; the alert kind when left out
     * @param text     the general text to send, with no amount and no name; the service does not start when a kind that is sent has none
     */
    public record Route(@DefaultValue("true") boolean enabled,
                        @NotNull @Pattern(regexp = "PUSH|EMAIL|SMS|PUSH_AND_EMAIL") @DefaultValue("PUSH") String channel,
                        String template, String text) {
    }
}
