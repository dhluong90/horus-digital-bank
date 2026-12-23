package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.AlertNotices;
import java.sql.Timestamp;
import java.time.Clock;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcAlertNotices implements AlertNotices {

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcAlertNotices(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public boolean told(String tenantId, String eventId) {
        return jdbc.sql("SELECT count(*) FROM prc_alert_notice WHERE tenant_id = :t AND event_id = :e")
                .param("t", tenantId).param("e", eventId).query(Long.class).single() > 0;
    }

    @Override
    public void markTold(String tenantId, String eventId, String alertId, String kind) {
        jdbc.sql("INSERT INTO prc_alert_notice (tenant_id, event_id, alert_id, kind, notified_at) VALUES (:t, :e, :a, :k, :now)"
                        + " ON CONFLICT (tenant_id, event_id) DO NOTHING")
                .param("t", tenantId).param("e", eventId).param("a", alertId).param("k", kind)
                .param("now", Timestamp.from(clock.instant())).update();
    }
}
