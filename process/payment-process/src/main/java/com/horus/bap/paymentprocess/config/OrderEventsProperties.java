package com.horus.bap.paymentprocess.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Configuration for consuming {@code payments.order.*} events and retrying correlation on late catch arming (W98), and for starting the
 * occurrences of standing instructions (#312). {@code occurrenceLimitChannel} is the channel of the bank's caps that applies to a payment
 * no customer is making (MOBILE or WEB); empty means the strictest cap. {@code occurrenceClaimLease}
 * is how long a claimed occurrence with no payment is left before a start that died is taken over; the sweep looks every
 * {@code occurrenceSweepInterval}.
 */
@ConfigurationProperties("payment-process.events")
public record OrderEventsProperties(
        @DefaultValue("false") boolean consumerEnabled,
        @DefaultValue("payments.events.v1") String topic,
        @DefaultValue("payment-process") String groupId,
        @DefaultValue({"500ms", "1500ms", "3000ms"}) List<Duration> retryBackoffs,
        @DefaultValue("payment-process-occurrences") String occurrenceGroupId,
        @DefaultValue("") String occurrenceLimitChannel,
        @DefaultValue("2m") Duration occurrenceClaimLease,
        @DefaultValue("1m") Duration occurrenceSweepInterval) {
}
