package com.horus.bap.coreacl.adapter.out.persistence;

import com.horus.bap.coreacl.application.port.out.MessageLog;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;

/** {@link MessageLog} on {@code cac_message_log}; append-only, every query by tenant (T-04). */
public final class JdbcMessageLog implements MessageLog {

    /**
     * The last log kinds after which the core may hold the hold: a timeout, or a crash after the call was written and
     * before its answer was (review of #273, S2). The hub side treats {@code SUBMITTING} the same way.
     */
    private static final Set<String> UNKNOWN_AFTER = Set.of("UNCONFIRMED", "PLACE", "RESEND");

    private final JdbcClient jdbc;

    public JdbcMessageLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(String tenantId, String reference, String key, String kind, String detail) {
        jdbc.sql("INSERT INTO cac_message_log (tenant_id, reference, idem_key, kind, detail) VALUES (?, ?, ?, ?, ?)")
                .params(tenantId, reference, key, kind, detail).update();
    }

    @Override
    public boolean outcomeUnknown(String tenantId, String key) {
        return jdbc.sql("SELECT kind FROM cac_message_log WHERE tenant_id = ? AND idem_key = ? ORDER BY id DESC LIMIT 1")
                .params(tenantId, key).query(String.class).optional().map(UNKNOWN_AFTER::contains).orElse(false);
    }
}
