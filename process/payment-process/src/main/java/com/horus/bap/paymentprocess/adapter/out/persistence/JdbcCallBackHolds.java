package com.horus.bap.paymentprocess.adapter.out.persistence;

import com.horus.bap.paymentprocess.application.port.out.CallBackHoldGateway.Hold;
import com.horus.bap.paymentprocess.application.port.out.CallBackHolds;
import java.sql.Timestamp;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

public class JdbcCallBackHolds implements CallBackHolds {

    private final JdbcClient jdbc;
    private final Clock clock;

    public JdbcCallBackHolds(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public void save(String tenantId, String paymentId, Hold hold) {
        jdbc.sql("""
                INSERT INTO prc_callback_hold (tenant_id, payment_id, status, call_back_by, hold_expires_at, updated_at)
                VALUES (:t, :p, :s, :c, :e, :now)
                ON CONFLICT (tenant_id, payment_id) DO UPDATE SET status = EXCLUDED.status, call_back_by = EXCLUDED.call_back_by,
                    hold_expires_at = EXCLUDED.hold_expires_at, updated_at = EXCLUDED.updated_at""")
                .param("t", tenantId).param("p", paymentId).param("s", hold.status()).param("c", Timestamp.from(hold.callBackBy()))
                .param("e", Timestamp.from(hold.holdExpiresAt())).param("now", Timestamp.from(clock.instant())).update();
    }

    @Override
    public Optional<Hold> find(String tenantId, String paymentId) {
        return jdbc.sql("SELECT status, call_back_by, hold_expires_at FROM prc_callback_hold WHERE tenant_id = :t AND payment_id = :p")
                .param("t", tenantId).param("p", paymentId)
                .query((rs, n) -> new Hold(rs.getString("status"), rs.getTimestamp("call_back_by").toInstant(),
                        rs.getTimestamp("hold_expires_at").toInstant()))
                .optional();
    }

    @Override
    public List<HeldPayment> findHeld(String tenantId, String customerId, int limit) {
        return jdbc.sql("""
                SELECT h.payment_id, h.status, h.call_back_by, h.hold_expires_at
                FROM prc_callback_hold h
                JOIN prc_payment_case c ON c.tenant_id = h.tenant_id AND c.payment_id = h.payment_id
                WHERE h.tenant_id = :t AND c.customer_id = :c AND c.status = 'PENDING' AND h.status = 'HELD'
                ORDER BY c.created_at DESC, h.payment_id DESC
                LIMIT :n""")
                .param("t", tenantId).param("c", customerId).param("n", limit)
                .query((rs, n) -> new HeldPayment(rs.getString("payment_id"), new Hold(rs.getString("status"),
                        rs.getTimestamp("call_back_by").toInstant(), rs.getTimestamp("hold_expires_at").toInstant())))
                .list();
    }
}
