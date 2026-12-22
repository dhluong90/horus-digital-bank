package com.horus.bap.payments.adapter.out.persistence;

import com.horus.bap.payments.application.port.out.ReturnStore;
import com.horus.bap.payments.domain.model.OrderReturn;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcReturnStore implements ReturnStore {

    private final JdbcClient jdbc;

    public JdbcReturnStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(OrderReturn r) {
        return jdbc.sql("""
                INSERT INTO pay_order_return (tenant_id, payment_id, event_id, state, hub_reference, return_reference, recall_id,
                    reason_code, iso_reason_code, hub_sequence, status_at, held_at, applied_at)
                VALUES (:t, :p, :e, :s, :hr, :rr, :rid, :rc, :iso, :seq, :sa, :held, :applied) ON CONFLICT DO NOTHING""")
                .param("t", r.tenantId()).param("p", r.paymentId()).param("e", r.eventId()).param("s", r.state().name())
                .param("hr", r.hubReference()).param("rr", r.returnReference()).param("rid", r.recallId())
                .param("rc", r.reasonCode()).param("iso", r.isoReasonCode()).param("seq", r.hubSequence())
                .param("sa", ts(r.statusAt())).param("held", ts(r.heldAt())).param("applied", ts(r.appliedAt())).update() == 1;
    }

    @Override
    public Optional<OrderReturn> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT * FROM pay_order_return WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId).query(JdbcReturnStore::map).optional();
    }

    @Override
    public void markApplied(String tenantId, String paymentId, Instant at) {
        jdbc.sql("UPDATE pay_order_return SET state = 'APPLIED', applied_at = :at WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId).param("at", ts(at)).update();
    }

    private static OrderReturn map(ResultSet rs, int n) throws SQLException {
        return new OrderReturn(rs.getString("tenant_id"), rs.getString("payment_id"), rs.getString("event_id"),
                OrderReturn.State.valueOf(rs.getString("state")), rs.getString("hub_reference"), rs.getString("return_reference"),
                rs.getString("recall_id"), rs.getString("reason_code"), rs.getString("iso_reason_code"), (Long) rs.getObject("hub_sequence"),
                instant(rs, "status_at"), instant(rs, "held_at"), instant(rs, "applied_at"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
