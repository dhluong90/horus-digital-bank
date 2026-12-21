package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.TrackingStore;
import com.horus.bap.payments.domain.model.v2.TrackingStep;
import java.sql.Timestamp;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcTrackingStore implements TrackingStore {

    private final JdbcClient jdbc;

    public JdbcTrackingStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean record(String tenantId, String paymentId, TrackingStep s) {
        Integer higher = jdbc.sql("SELECT count(*) FROM pay_order_tracking WHERE tenant_id = ? AND payment_id = ? AND sequence >= ?")
                .params(tenantId, paymentId, s.sequence()).query(Integer.class).single();
        if (higher > 0) {
            return false;
        }
        jdbc.sql("""
                INSERT INTO pay_order_tracking (tenant_id, payment_id, sequence, step, agent_bic, agent_name, tracked_at, hub_message_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(tenantId, paymentId, s.sequence(), s.step(), s.agentBic(), s.agentName(), Timestamp.from(s.trackedAt()),
                        s.hubMessageId())
                .update();
        return true;
    }

    @Override
    public List<TrackingStep> steps(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_order_tracking WHERE tenant_id = ? AND payment_id = ? ORDER BY sequence")
                .params(tenantId, paymentId)
                .query((r, i) -> new TrackingStep(r.getString("step"), r.getInt("sequence"), r.getString("agent_bic"),
                        r.getString("agent_name"), r.getTimestamp("tracked_at").toInstant(), r.getString("hub_message_id")))
                .list();
    }
}
