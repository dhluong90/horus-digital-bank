package com.horus.bap.paymentprocess.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Configuration for consuming {@code payments.order.*} events and retrying correlation on late catch arming (W98). */
@ConfigurationProperties("payment-process.events")
public record OrderEventsProperties(
        @DefaultValue("false") boolean consumerEnabled,
        @DefaultValue("payments.events.v1") String topic,
        @DefaultValue("payment-process") String groupId,
        @DefaultValue({"500ms", "1500ms", "3000ms"}) List<Duration> retryBackoffs) {
}
