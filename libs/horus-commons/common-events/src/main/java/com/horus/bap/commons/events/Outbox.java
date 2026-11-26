package com.horus.bap.commons.events;

import com.horus.bap.commons.web.Ulid;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.ObjectMapper;

/**
 * Transactional outbox (AP-21). {@link #append} writes a CloudEvents 1.0 message (structured JSON mode, AP-20) in the same
 * transaction as the state change; {@link OutboxRelay} publishes it to Kafka later, at least once.
 *
 * <p>Table columns: id, tenant_id, topic, event_key, event_type, payload, created_at, published_at, attempts.
 */
public final class Outbox {

    private static final Pattern TABLE = Pattern.compile("[a-z][a-z0-9_]*");

    private final JdbcClient jdbc;
    private final ObjectMapper json;
    private final String table;
    private final String topic;
    private final String source;

    public Outbox(JdbcClient jdbc, ObjectMapper json, String table, String topic, String source) {
        if (!TABLE.matcher(table).matches()) {
            throw new IllegalArgumentException("bad table name");
        }
        this.jdbc = jdbc;
        this.json = json;
        this.table = table;
        this.topic = topic;
        this.source = source;
    }

    public String table() {
        return table;
    }

    public String topic() {
        return topic;
    }

    /** Appends one event. Call it inside the transaction of the state change. */
    public void append(String tenantId, String type, String subject, String correlationId, String uetr, Object data) {
        String id = Ulid.next();
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("specversion", "1.0");
        event.put("id", id);
        event.put("source", source);
        event.put("type", type);
        event.put("subject", subject);
        event.put("time", Instant.now().toString());
        event.put("datacontenttype", "application/json");
        event.put("tenantid", tenantId);
        event.put("correlationid", correlationId);
        if (uetr != null) {
            event.put("uetr", uetr);
        }
        event.put("data", data);
        jdbc.sql("INSERT INTO " + table + " (id, tenant_id, topic, event_key, event_type, payload) VALUES (?, ?, ?, ?, ?, ?::jsonb)")
                .params(id, tenantId, topic, tenantId + ":" + subject, type, json.writeValueAsString(event)).update();
    }
}
