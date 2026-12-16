package com.horus.bap.commons.events;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes unsent outbox rows to Kafka in insertion order. Several replicas may run it: rows are claimed with
 * FOR UPDATE SKIP LOCKED. A failed send leaves the row for the next round (at least once, AP-21).
 */
public class OutboxRelay {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelay.class);

    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final TransactionTemplate tx;
    private final String table;
    private final int batchSize;
    private final String orderColumn;

    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx, String table, int batchSize) {
        this(jdbc, kafka, tx, table, batchSize, "created_at");
    }

    /** @param orderColumn the column rows are published in, then {@code id}; validated by {@link EventsProperties} */
    public OutboxRelay(JdbcClient jdbc, KafkaTemplate<String, String> kafka, TransactionTemplate tx, String table, int batchSize,
                       String orderColumn) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.tx = tx;
        this.table = table;
        this.batchSize = batchSize;
        this.orderColumn = orderColumn;
    }

    @Scheduled(fixedDelayString = "${horus.events.relay.poll-interval:500ms}")
    public void publishPending() {
        try {
            while (Boolean.TRUE.equals(tx.execute(status -> publishBatch()))) {
                // keep draining while a batch was full
            }
        } catch (RuntimeException e) {
            LOG.warn("outbox relay will retry: {}", e.toString());
        }
    }

    private boolean publishBatch() {
        List<Row> rows = jdbc.sql("SELECT id, topic, event_key, payload::text FROM " + table
                        + " WHERE published_at IS NULL ORDER BY " + orderColumn + ", id LIMIT ? FOR UPDATE SKIP LOCKED")
                .params(batchSize).query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4))).list();
        for (Row row : rows) {
            try {
                kafka.send(row.topic, row.key, row.payload).get(5, TimeUnit.SECONDS);
            } catch (Exception e) {
                jdbc.sql("UPDATE " + table + " SET attempts = attempts + 1 WHERE id = ?").params(row.id).update();
                throw new IllegalStateException("send failed for " + row.id, e);
            }
            jdbc.sql("UPDATE " + table + " SET published_at = now(), attempts = attempts + 1 WHERE id = ?").params(row.id).update();
        }
        return rows.size() == batchSize;
    }

    private record Row(String id, String topic, String key, String payload) {
    }
}
