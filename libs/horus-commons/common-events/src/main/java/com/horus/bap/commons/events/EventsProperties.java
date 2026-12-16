package com.horus.bap.commons.events;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param topic        the one topic this service produces to, {@code <service>.events.v1} (D-031)
 * @param source       CloudEvents source, {@code /horus/dbk/<service>}
 * @param outboxTable  this service's outbox table, for example {@code pay_outbox}
 * @param relayEnabled publish outbox rows to Kafka; tests switch it off and read the table
 * @param batchSize    rows per relay round
 * @param orderColumn  column the relay publishes in, a plain column name; default {@code created_at}. A table with a write-order
 *                     column such as an identity {@code seq} sets it, because {@code created_at} is the transaction start and
 *                     does not order two events of one transaction (#385)
 */
@ConfigurationProperties("horus.events")
public record EventsProperties(String topic, String source, String outboxTable, Boolean relayEnabled, Integer batchSize,
                               String orderColumn) {

    public EventsProperties {
        relayEnabled = relayEnabled == null || relayEnabled;
        batchSize = batchSize == null ? 50 : batchSize;
        orderColumn = orderColumn == null || orderColumn.isBlank() ? "created_at" : orderColumn.trim();
        if (!orderColumn.matches("[a-z_][a-z0-9_]*")) {
            throw new IllegalArgumentException("horus.events.order-column must be a plain lower-case column name");
        }
    }
}
