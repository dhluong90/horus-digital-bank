package com.horus.bap.commons.events;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param topic        the one topic this service produces to, {@code <service>.events.v1} (D-031)
 * @param source       CloudEvents source, {@code /horus/dbk/<service>}
 * @param outboxTable  this service's outbox table, for example {@code pay_outbox}
 * @param relayEnabled publish outbox rows to Kafka; tests switch it off and read the table
 * @param batchSize    rows per relay round
 */
@ConfigurationProperties("horus.events")
public record EventsProperties(String topic, String source, String outboxTable, Boolean relayEnabled, Integer batchSize) {

    public EventsProperties {
        relayEnabled = relayEnabled == null || relayEnabled;
        batchSize = batchSize == null ? 50 : batchSize;
    }
}
